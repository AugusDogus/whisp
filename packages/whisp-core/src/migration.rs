//! One-time import of the shipping Expo app's on-device state into the
//! native layout. The native apps ship under the Expo app's bundle IDs, so an
//! App Store / Play update replaces the Expo binary in place and leaves its
//! files and secure-store items behind. See `docs/native/migration.md`.
//!
//! Native reads the Expo formats (expo-secure-store Keychain items or
//! SharedPreferences, expo-file-system directories) and hands them over as a
//! [`LegacyInstall`]; Rust validates and imports them:
//!
//! 1. Each `<documents>/mls-v1/<base64url(user id)>/` account whose identity
//!    opens with its `whisp.mls.v1.<account>` storage key is copied to a
//!    staging directory, verified again there, its key is written to the
//!    native `SecureStore`, and the staging directory is renamed into place.
//! 2. The Better Auth cookie jar (`whisp_cookie`) and cached session
//!    (`whisp_session_data`) become the native stored session.
//! 3. iOS background-transfer receipts become native transfer receipts.
//! 4. The Expo onboarding flag (`whisp_onboarding_complete`) is reported as
//!    [`LegacyImportReport::onboarding_complete`].
//!
//! Nothing legacy is deleted on that launch. A later launch re-opens every
//! imported identity from the native copy and only then deletes the legacy
//! files and tells native which legacy secure items to keep (the rest are
//! deleted by native, then [`LegacyImporter::finish`] closes the import).
use crate::{
    Account, CoreError, SecureStore, WhispCore, client::blocking, config::ValidatedConfig,
    cookies::CookieJar, device::AccountPaths, device::manifest_device_id, send::TransferReceipt,
    session::StoredCookie, session::StoredSession, timestamp,
};
use serde::{Deserialize, Serialize};
use std::{
    collections::HashMap,
    fs,
    io::{self, Write},
    path::{Path, PathBuf},
    sync::{Arc, OnceLock},
    time::SystemTime,
};
use whisp_mls::{MlsClient, decode_base64, encode_base64};

/// expo-secure-store key of the Better Auth cookie jar (`storagePrefix: "whisp"`).
const COOKIE_KEY: &str = "whisp_cookie";
/// expo-secure-store key of the cached `get-session` response.
const SESSION_DATA_KEY: &str = "whisp_session_data";
/// expo-secure-store key the Expo onboarding screen set to `"true"` when it
/// finished (`SecureStore.setItemAsync`, not chunked).
const ONBOARDING_KEY: &str = "whisp_onboarding_complete";
/// `@better-auth/expo` 1.6 marks a value split across `<key>.0..N` chunks.
const CHUNK_MARKER: &str = "\u{1}ba-chunks:";
/// Expo MLS storage key names: `whisp.mls.v1.<base64url(user id)>`.
const LEGACY_KEY_PREFIX: &str = "whisp.mls.v1.";
/// Expo MLS state root under `FileSystem.documentDirectory`.
const LEGACY_MLS_DIR: &str = "mls-v1";
/// Import marker under `app_data_dir`.
const MARKER_FILE: &str = "legacy-import.json";
/// Staging directory name next to an account's native `mls` root.
const STAGING_DIR: &str = "mls.importing";
/// Launches that read secure storage before an item that stays unreadable
/// (or a read that keeps failing) is given up as `UnreadableKey`/`Unreadable`.
/// A transient Keystore or Keychain failure must not lose an identity, but a
/// key that is gone for good must not block encryption forever.
const MAX_READ_ATTEMPTS: u32 = 3;

/// What native read from the Expo install. Paths are absolute, without `file://`.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct LegacyInstall {
    /// expo-file-system `documentDirectory`: iOS `Documents`, Android `filesDir`.
    pub document_dir: String,
    /// expo-file-system `cacheDirectory`: iOS `Library/Caches`, Android `cacheDir`.
    pub cache_dir: String,
    /// iOS only: `Library/Application Support/whisp-send-receipts`, where the
    /// Expo background `URLSession` recorded finished uploads. `None` on Android.
    pub send_receipt_dir: Option<String>,
    pub secure_items: LegacySecureItems,
}

/// The Expo secure-store contents, decoded by native.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum LegacySecureItems {
    /// Every item native could find. `unreadable_keys` names items that exist
    /// but could not be decrypted (for example a missing Keystore key).
    Read {
        items: Vec<LegacySecureItem>,
        unreadable_keys: Vec<String>,
    },
    /// The device is locked (iOS `errSecInteractionNotAllowed`). Retry after unlock.
    Locked,
    /// Reading secure storage failed for another reason (`reason` is
    /// diagnostic and holds no secret). Retried on the next launch.
    Unavailable { reason: String },
}

/// One expo-secure-store item: its key as JavaScript wrote it, and its UTF-8 value.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct LegacySecureItem {
    pub key: String,
    pub value: String,
}

/// What happened to one Expo account's encryption state.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
#[serde(rename_all = "camelCase")]
pub struct LegacyAccountImport {
    pub user_id: String,
    pub result: LegacyAccountResult,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Enum)]
#[serde(tag = "kind", rename_all = "camelCase")]
pub enum LegacyAccountResult {
    /// The identity, keys, conversations, and send journal now live in the
    /// native layout. `queued_sends` resume through the normal outbox.
    #[serde(rename_all = "camelCase")]
    Imported {
        device_id: String,
        queued_sends: u32,
    },
    /// This install already had a different native device for the account
    /// (`None`: its manifest is unreadable); the native one is kept and the
    /// Expo copy stays on disk untouched.
    #[serde(rename_all = "camelCase")]
    KeptNativeDevice { device_id: Option<String> },
    /// The Expo state could not be imported; it stays on disk untouched.
    Failed { reason: LegacyAccountFailure },
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, uniffi::Enum)]
#[serde(rename_all = "camelCase")]
pub enum LegacyAccountFailure {
    /// No `whisp.mls.v1.<account>` item: Expo itself could not open this identity.
    MissingKey,
    /// The key item exists but native could not decrypt it.
    UnreadableKey,
    /// The stored key does not open `identity.age` (wrong key or damaged file).
    WrongKey,
    /// `device.json` is unreadable or invalid.
    DamagedState,
}

/// What happened to the Expo sign-in.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Enum)]
#[serde(tag = "kind", rename_all = "camelCase")]
pub enum LegacySessionImport {
    /// The user stays signed in as `account`.
    Imported { account: Account },
    /// The Expo app was signed out.
    SignedOut,
    /// The Expo session had expired. Sign in again.
    Expired,
    /// The cookie jar or cached account could not be read. Sign in again.
    Unreadable,
    /// A native session already existed and was kept.
    KeptNative,
}

/// The persistent result of an import, for the UI.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
#[serde(rename_all = "camelCase")]
pub struct LegacyImportReport {
    pub accounts: Vec<LegacyAccountImport>,
    pub session: LegacySessionImport,
    /// The Expo app finished onboarding on this install
    /// (`whisp_onboarding_complete` was `"true"`), so native can skip its own.
    /// `false` when the item was absent or unreadable. Markers written before
    /// this field existed read as `false`.
    #[serde(default)]
    #[uniffi(default = false)]
    pub onboarding_complete: bool,
}

/// Where the import stands, read from the marker only (no secure storage).
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum LegacyImportStatus {
    /// Not imported yet: read the Expo install and call `run`.
    Pending,
    /// Imported on an earlier launch; call `run` again to verify and retire
    /// the Expo copy.
    AwaitingVerification { report: LegacyImportReport },
    /// Done. `report` is `None` when the install had no Expo data.
    Finished { report: Option<LegacyImportReport> },
}

/// The result of one `run`.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum LegacyImportOutcome {
    /// No Expo data on this install. Nothing will be read again.
    NothingToImport,
    /// Imported on this launch. The Expo copy is kept until a later launch
    /// verifies the native copy. Check `report` for accounts or a sign-in
    /// that could not be carried over.
    Imported { report: LegacyImportReport },
    /// A later launch opened every imported identity from the native copy and
    /// deleted the Expo files. Native now deletes every Expo secure-store item
    /// except `retain_secure_keys` (identities that could not be imported) and
    /// its own Expo leftovers, then calls `finish`.
    Verified {
        report: LegacyImportReport,
        retain_secure_keys: Vec<String>,
    },
    /// Already finished; nothing was read.
    Finished { report: Option<LegacyImportReport> },
    /// Secure storage is locked. Nothing changed; run again after unlock.
    Locked,
    /// The import could not complete. Nothing legacy was deleted and it runs
    /// again on the next launch. Signing in works meanwhile, but encryption
    /// stays unavailable for accounts still waiting to be imported, so no new
    /// device supersedes their Expo identity.
    Failed { reason: LegacyImportFailure },
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum LegacyImportFailure {
    /// A file write, or a secure-storage read or write, failed (for example,
    /// the disk is full).
    Storage { operation: String, reason: String },
    /// An identity imported on an earlier launch no longer opens from the
    /// native copy. The Expo copy is kept for diagnosis.
    VerificationFailed { user_id: String },
}

/// Persisted under `app_data_dir/legacy-import.json`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "state", rename_all = "camelCase")]
enum Marker {
    /// An import began but did not complete (`Locked`, a failed read or
    /// write, or items it reads again). No native identity may be created for
    /// `accounts` (user IDs) meanwhile: it would supersede their Expo identity
    /// for good. `None` when the Expo accounts could not be listed, which
    /// blocks every account. `attempts` counts launches whose secure items
    /// (or some of them, or the account list) could not be read, up to
    /// [`MAX_READ_ATTEMPTS`]. `session` is the Expo sign-in's import once it
    /// happened: a retry keeps it instead of importing the sign-in again,
    /// which would undo a sign-out made meanwhile.
    Pending {
        accounts: Option<Vec<String>>,
        #[serde(default)]
        attempts: u32,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        session: Option<LegacySessionImport>,
    },
    /// `launch` identifies the process that imported, so verification only
    /// happens on a later launch.
    Imported {
        launch: String,
        report: LegacyImportReport,
    },
    Finished {
        report: Option<LegacyImportReport>,
    },
}

/// Runs the Expo import. Construct with the process's `WhispCore` and call
/// before `restore_session` on the foreground start; see
/// `docs/native/migration.md` for the native sequence.
#[derive(uniffi::Object)]
pub struct LegacyImporter {
    core: Arc<WhispCore>,
}

/// Identifies this process, so "a later launch" can be told apart from a
/// second call in the same launch.
fn this_launch() -> &'static str {
    static LAUNCH: OnceLock<String> = OnceLock::new();
    LAUNCH.get_or_init(whisp_mls::new_id)
}

#[whisp_core_macros::export]
impl LegacyImporter {
    #[uniffi::constructor]
    pub fn new(core: Arc<WhispCore>) -> Arc<Self> {
        Arc::new(Self { core })
    }

    /// Reads the import marker. Cheap, no secure storage: when it says
    /// `Finished`, native never needs to read the Expo install again.
    pub fn status(&self) -> Result<LegacyImportStatus, CoreError> {
        Ok(match read_marker(&self.core.config)? {
            None | Some(Marker::Pending { .. }) => LegacyImportStatus::Pending,
            Some(Marker::Imported { report, .. }) => {
                LegacyImportStatus::AwaitingVerification { report }
            }
            Some(Marker::Finished { report }) => LegacyImportStatus::Finished { report },
        })
    }

    /// Imports (first launch) or verifies and retires (a later launch) the
    /// Expo install. Idempotent and safe to interrupt at any point.
    pub async fn run(&self, install: LegacyInstall) -> Result<LegacyImportOutcome, CoreError> {
        // No session may be written or restored meanwhile.
        let _session = self.core.session_write().await;
        let config = self.core.config.clone();
        // Hold every target account's device lease, like any native device
        // operation, so no background worker touches a root being replaced.
        let listed = install.clone();
        let roots = blocking(move || native_roots(&config, &listed)).await?;
        let mut leases = Vec::with_capacity(roots.len());
        for root in &roots {
            leases.push(crate::device::lease(root).await?);
        }
        let config = self.core.config.clone();
        let store = Arc::clone(&self.core.secure_store);
        let outcome =
            blocking(move || run(&config, &*store, &install, this_launch(), SystemTime::now()))
                .await;
        drop(leases);
        outcome
    }

    /// Closes the import after native deleted the Expo secure-store items
    /// `Verified` allowed it to delete. Idempotent.
    pub async fn finish(&self) -> Result<(), CoreError> {
        let config = self.core.config.clone();
        blocking(move || finish(&config)).await
    }
}

pub(crate) fn run(
    config: &ValidatedConfig,
    store: &dyn SecureStore,
    install: &LegacyInstall,
    launch: &str,
    now: SystemTime,
) -> Result<LegacyImportOutcome, CoreError> {
    let result = match read_marker(config)? {
        Some(Marker::Finished { report }) => return Ok(LegacyImportOutcome::Finished { report }),
        // Same launch: verification waits for a relaunch.
        Some(Marker::Imported {
            launch: imported,
            report,
        }) if imported == launch => return Ok(LegacyImportOutcome::Imported { report }),
        Some(Marker::Imported { report, .. }) => verify_and_retire(config, store, install, report),
        None => import(config, store, install, launch, now, 0, None),
        Some(Marker::Pending {
            attempts, session, ..
        }) => import(config, store, install, launch, now, attempts, session),
    };
    match result {
        Err(CoreError::ProtectedDataUnavailable) => Ok(LegacyImportOutcome::Locked),
        Err(CoreError::Storage { operation, reason }) => Ok(LegacyImportOutcome::Failed {
            reason: LegacyImportFailure::Storage { operation, reason },
        }),
        other => other,
    }
}

pub(crate) fn finish(config: &ValidatedConfig) -> Result<(), CoreError> {
    match read_marker(config)? {
        Some(Marker::Imported { report, .. }) => write_marker(
            config,
            &Marker::Finished {
                report: Some(report),
            },
        ),
        Some(Marker::Finished { .. }) => Ok(()),
        None | Some(Marker::Pending { .. }) => Err(CoreError::input(
            "legacy import",
            "nothing was imported yet; call run first",
        )),
    }
}

fn import(
    config: &ValidatedConfig,
    store: &dyn SecureStore,
    install: &LegacyInstall,
    launch: &str,
    now: SystemTime,
    attempts: u32,
    imported_session: Option<LegacySessionImport>,
) -> Result<LegacyImportOutcome, CoreError> {
    let legacy = LegacyPaths::new(install);
    let last_attempt = attempts + 1 >= MAX_READ_ATTEMPTS;
    let accounts = match legacy.accounts() {
        Ok(accounts) => accounts,
        Err(error) => {
            // Which accounts wait is unknown, so none may get a new identity
            // until a launch lists them, or the attempts are given up.
            let pending = Marker::Pending {
                accounts: if last_attempt { Some(Vec::new()) } else { None },
                attempts: attempts + 1,
                session: imported_session,
            };
            write_marker(config, &pending)?;
            return Err(error);
        }
    };
    let ids = |accounts: &[LegacyAccount]| accounts.iter().map(|a| a.user_id.clone()).collect();
    if !accounts.is_empty() {
        // Before anything can fail: until the final marker, a sign-in must
        // not create a native identity for these accounts.
        write_marker(
            config,
            &Marker::Pending {
                accounts: Some(ids(&accounts)),
                attempts,
                session: imported_session.clone(),
            },
        )?;
    }
    // Decrypted whisps a crash left behind are plaintext: never keep them.
    remove_path(&legacy.cache.join("whisp-decrypted"))?;
    let items = match &install.secure_items {
        // Without the Keychain the cookie jar and keys are unknown.
        LegacySecureItems::Locked => return Ok(LegacyImportOutcome::Locked),
        LegacySecureItems::Unavailable { reason } if !last_attempt => {
            write_marker(
                config,
                &Marker::Pending {
                    accounts: Some(ids(&accounts)),
                    attempts: attempts + 1,
                    session: imported_session,
                },
            )?;
            return Err(CoreError::storage("legacy secure storage read", reason));
        }
        // Given up: every item counts as unreadable.
        LegacySecureItems::Unavailable { .. } => SecureItems::unreadable(),
        LegacySecureItems::Read {
            items,
            unreadable_keys,
        } => SecureItems::new(items, unreadable_keys),
    };
    let session = legacy_session(&items, now);
    if accounts.is_empty() && matches!(session, LegacySession::SignedOut) && !legacy.has_leftovers()
    {
        write_marker(config, &Marker::Finished { report: None })?;
        return Ok(LegacyImportOutcome::NothingToImport);
    }
    let mut imported = Vec::new();
    for account in &accounts {
        let result = import_account(config, store, &items, account)?;
        if let LegacyAccountResult::Imported { device_id, .. } = &result {
            import_receipts(config, &legacy, account, device_id)?;
        }
        imported.push(LegacyAccountImport {
            user_id: account.user_id.clone(),
            result,
        });
    }
    // Imported (or settled) on an earlier attempt: a sign-out since then stands.
    let session = match imported_session {
        Some(done) if done != LegacySessionImport::Unreadable => done,
        _ => import_session(store, session)?,
    };
    let report = LegacyImportReport {
        accounts: imported,
        session,
        onboarding_complete: matches!(items.raw(ONBOARDING_KEY), Item::Value(value) if value == "true"),
    };
    // An item native could not decrypt may be a transient Keystore failure:
    // read everything again on the next launch instead of losing the identity.
    let retry: Vec<String> = report
        .accounts
        .iter()
        .filter(|a| {
            a.result
                == LegacyAccountResult::Failed {
                    reason: LegacyAccountFailure::UnreadableKey,
                }
        })
        .map(|a| a.user_id.clone())
        .collect();
    let retry_session = report.session == LegacySessionImport::Unreadable
        && [COOKIE_KEY, SESSION_DATA_KEY]
            .iter()
            .any(|key| matches!(items.get(key), Item::Unreadable));
    if !last_attempt && (!retry.is_empty() || retry_session) {
        write_marker(
            config,
            &Marker::Pending {
                accounts: Some(retry),
                attempts: attempts + 1,
                session: Some(report.session.clone()),
            },
        )?;
        return Ok(LegacyImportOutcome::Imported { report });
    }
    write_marker(
        config,
        &Marker::Imported {
            launch: launch.to_owned(),
            report: report.clone(),
        },
    )?;
    Ok(LegacyImportOutcome::Imported { report })
}

/// Refuses to create a native identity for `user_id` while its Expo identity
/// still waits to be imported (marker `Pending`): the new device would make
/// the import keep it, and the Expo device, its queued whisps, and every whisp
/// sent to it would be lost. Call under the account's device lease, before
/// `open_locked` may create an identity. An unreadable marker never blocks
/// (the import cannot run again until it is deleted).
pub(crate) fn ensure_not_awaiting_import(
    config: &ValidatedConfig,
    root: &Path,
    user_id: &str,
) -> Result<(), CoreError> {
    if !matches!(manifest_device_id(root), Ok(None)) {
        return Ok(());
    }
    match read_marker(config) {
        Ok(Some(Marker::Pending { accounts, .. }))
            if accounts.as_ref().is_none_or(|ids| ids.iter().any(|a| a == user_id)) =>
        {
            Err(CoreError::ProtocolFailure {
                operation: "encryption setup".into(),
                reason: "whisp is still moving this account's encryption from the previous version of the app. Restart whisp to finish the update, then try again; whisps from before the update are kept".into(),
            })
        }
        _ => Ok(()),
    }
}

/// A later launch: every imported identity must open from the native copy
/// with the native key before anything legacy is deleted.
fn verify_and_retire(
    config: &ValidatedConfig,
    store: &dyn SecureStore,
    install: &LegacyInstall,
    report: LegacyImportReport,
) -> Result<LegacyImportOutcome, CoreError> {
    // A background launch may have access to the new device keys while
    // the old Keychain items still require an unlock. Defer both cleanups.
    if matches!(install.secure_items, LegacySecureItems::Locked) {
        return Ok(LegacyImportOutcome::Locked);
    }
    let legacy = LegacyPaths::new(install);
    let mut retain = Vec::new();
    for account in &report.accounts {
        let paths = AccountPaths::new(&config.app_data_dir, &account.user_id);
        let name = account_name(&account.user_id);
        match &account.result {
            LegacyAccountResult::Imported { device_id, .. } => {
                let opens = match manifest_device_id(&paths.root) {
                    // `reset_encryption` or `delete_account` replaced or removed
                    // the imported device since: the user gave up that identity
                    // on purpose, so its Expo copy is retired like an imported one.
                    Ok(None) => true,
                    Ok(Some(current)) if &current != device_id => true,
                    Ok(Some(_)) => store
                        .get(paths.storage_key_name.clone())?
                        .and_then(|bytes| String::from_utf8(bytes).ok())
                        .is_some_and(|key| open_identity(&paths.root, &key).is_ok()),
                    Err(_) => false,
                };
                if !opens {
                    return Ok(LegacyImportOutcome::Failed {
                        reason: LegacyImportFailure::VerificationFailed {
                            user_id: account.user_id.clone(),
                        },
                    });
                }
            }
            LegacyAccountResult::KeptNativeDevice { .. } | LegacyAccountResult::Failed { .. } => {
                retain.push(format!("{LEGACY_KEY_PREFIX}{name}"));
            }
        }
    }
    for account in &report.accounts {
        if matches!(account.result, LegacyAccountResult::Imported { .. }) {
            let name = account_name(&account.user_id);
            remove_path(&legacy.mls.join(&name))?;
            remove_path(&legacy.mls.join(format!("{name}.lock")))?;
        }
    }
    // Only lock files of retired accounts may remain; keep anything else.
    if fs::read_dir(&legacy.mls).is_ok_and(|mut entries| entries.next().is_none()) {
        remove_path(&legacy.mls)?;
    }
    remove_path(&legacy.documents.join("whisp-encrypted"))?;
    remove_path(&legacy.cache.join("whisp-decrypted"))?;
    remove_path(&legacy.cache.join("profiles-v1.json"))?;
    if let Some(receipts) = &legacy.receipts {
        remove_path(receipts)?;
    }
    Ok(LegacyImportOutcome::Verified {
        report,
        retain_secure_keys: retain,
    })
}

fn import_account(
    config: &ValidatedConfig,
    store: &dyn SecureStore,
    items: &SecureItems,
    account: &LegacyAccount,
) -> Result<LegacyAccountResult, CoreError> {
    let failed = |reason| Ok(LegacyAccountResult::Failed { reason });
    let Ok(legacy_device) = manifest_device_id(&account.dir) else {
        return failed(LegacyAccountFailure::DamagedState);
    };
    let Some(legacy_device) = legacy_device else {
        return failed(LegacyAccountFailure::DamagedState);
    };
    let key = match items.get(&format!("{LEGACY_KEY_PREFIX}{}", account.name)) {
        Item::Missing => return failed(LegacyAccountFailure::MissingKey),
        Item::Unreadable => return failed(LegacyAccountFailure::UnreadableKey),
        Item::Value(key) => key,
    };
    if open_identity(&account.dir, &key).is_err() {
        return failed(LegacyAccountFailure::WrongKey);
    }
    let paths = AccountPaths::new(&config.app_data_dir, &account.user_id);
    let account_dir = account_dir(&paths)?;
    fs::create_dir_all(&account_dir)
        .map_err(|e| CoreError::storage("legacy account directory creation", e))?;
    match manifest_device_id(&paths.root) {
        Ok(Some(native)) if native == legacy_device => {
            let native_key = store
                .get(paths.storage_key_name.clone())?
                .and_then(|bytes| String::from_utf8(bytes).ok());
            // A rename that already happened: the key was written before it.
            if native_key.as_deref() == Some(key.as_str()) {
                return Ok(LegacyAccountResult::Imported {
                    device_id: native,
                    queued_sends: queued_sends(&paths.root),
                });
            }
            return Ok(LegacyAccountResult::KeptNativeDevice {
                device_id: Some(native),
            });
        }
        Ok(Some(native)) => {
            return Ok(LegacyAccountResult::KeptNativeDevice {
                device_id: Some(native),
            });
        }
        // An unreadable native manifest is native state; never replace it.
        Err(_) => return Ok(LegacyAccountResult::KeptNativeDevice { device_id: None }),
        Ok(None) => (),
    }
    // A native root without an identity only holds empty key/conversation
    // directories (identity is written first); it is safe to replace.
    remove_path(&paths.root)?;
    let staging = account_dir.join(STAGING_DIR);
    remove_path(&staging)?;
    copy_tree(&account.dir, &staging).map_err(|e| CoreError::storage("legacy state copy", e))?;
    if manifest_device_id(&staging).ok().flatten().as_ref() != Some(&legacy_device)
        || open_identity(&staging, &key).is_err()
    {
        remove_path(&staging)?;
        return Err(CoreError::storage(
            "legacy state copy verification",
            "the copied encryption identity did not open; the Expo copy is unchanged",
        ));
    }
    // Key first: a native identity must never exist without its key.
    store.set(paths.storage_key_name.clone(), key.into_bytes())?;
    fs::rename(&staging, &paths.root)
        .map_err(|e| CoreError::storage("legacy state activation", e))?;
    sync_dir(&account_dir).map_err(|e| CoreError::storage("legacy state activation", e))?;
    Ok(LegacyAccountResult::Imported {
        device_id: legacy_device,
        queued_sends: queued_sends(&paths.root),
    })
}

/// Turns Expo background-transfer receipts (`<device>:<job>`, `{deviceId, id,
/// success}`) for this device's queued jobs into native receipts, so a finished
/// upload is confirmed instead of sent again.
fn import_receipts(
    config: &ValidatedConfig,
    legacy: &LegacyPaths,
    account: &LegacyAccount,
    device_id: &str,
) -> Result<(), CoreError> {
    #[derive(Deserialize)]
    #[serde(rename_all = "camelCase")]
    struct Receipt {
        device_id: String,
        id: String,
        success: bool,
    }
    let Some(directory) = &legacy.receipts else {
        return Ok(());
    };
    let Ok(entries) = fs::read_dir(directory) else {
        return Ok(());
    };
    let jobs = AccountPaths::new(&config.app_data_dir, &account.user_id)
        .root
        .join("sends");
    for entry in entries.flatten() {
        let name = entry.file_name().to_string_lossy().into_owned();
        let Some((device, job)) = name.split_once(':') else {
            continue;
        };
        let Ok(receipt) = fs::read_to_string(entry.path())
            .map_err(|_| ())
            .and_then(|text| serde_json::from_str::<Receipt>(&text).map_err(|_| ()))
        else {
            continue;
        };
        if device != device_id
            || receipt.device_id != device
            || receipt.id != job
            || !jobs.join(job).join("job.age").is_file()
        {
            continue;
        }
        let tag = format!("{device}.{job}");
        let outcome = if receipt.success {
            crate::TransferOutcome::Completed { http_status: 200 }
        } else {
            crate::TransferOutcome::TransportError
        };
        if !config
            .transfer_receipt_dir()
            .join(format!("{tag}.json"))
            .exists()
        {
            TransferReceipt::record(config, &tag, outcome, SystemTime::now())?;
        }
    }
    Ok(())
}

fn import_session(
    store: &dyn SecureStore,
    session: LegacySession,
) -> Result<LegacySessionImport, CoreError> {
    let stored = match session {
        LegacySession::SignedOut => return Ok(LegacySessionImport::SignedOut),
        LegacySession::Expired => return Ok(LegacySessionImport::Expired),
        LegacySession::Unreadable => return Ok(LegacySessionImport::Unreadable),
        LegacySession::Live(stored) => stored,
    };
    match crate::session::read_stored(store) {
        Ok(None) => (),
        Ok(Some(_)) | Err(CoreError::Storage { .. }) => {
            return Ok(LegacySessionImport::KeptNative);
        }
        Err(other) => return Err(other),
    }
    let account = stored.account.clone();
    crate::session::write_stored(store, &stored)?;
    Ok(LegacySessionImport::Imported { account })
}

enum LegacySession {
    SignedOut,
    Expired,
    Unreadable,
    Live(StoredSession),
}

/// `getSetCookie` output: `{name: {value, expires: ISO string | null}}`.
#[derive(Deserialize)]
struct LegacyCookie {
    value: String,
    expires: Option<String>,
}

/// The `get-session` response `@better-auth/expo` caches.
#[derive(Deserialize)]
struct LegacySessionData {
    session: LegacySessionRecord,
    user: LegacyUser,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct LegacySessionRecord {
    expires_at: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct LegacyUser {
    id: String,
    name: String,
    image: Option<String>,
    discord_username: Option<String>,
}

fn legacy_session(items: &SecureItems, now: SystemTime) -> LegacySession {
    let now_ms = crate::session::unix_ms(now);
    let jar_text = match items.get(COOKIE_KEY) {
        Item::Missing => return LegacySession::SignedOut,
        Item::Unreadable => return LegacySession::Unreadable,
        Item::Value(text) => text,
    };
    let Ok(cookies) = serde_json::from_str::<HashMap<String, LegacyCookie>>(&jar_text) else {
        return LegacySession::Unreadable;
    };
    let mut jar = CookieJar::new();
    let mut had_token = false;
    for (name, cookie) in cookies {
        let expires_at_ms = match cookie.expires.as_deref() {
            None => None,
            Some(text) => match timestamp::parse_iso8601_ms(text) {
                Some(ms) => Some(u64::try_from(ms).unwrap_or(0)),
                None => return LegacySession::Unreadable,
            },
        };
        let token = name
            .trim_start_matches("__Secure-")
            .ends_with(".session_token");
        had_token |= token && !cookie.value.is_empty();
        if expires_at_ms.is_some_and(|at| at <= now_ms) {
            continue;
        }
        jar.insert(
            name,
            StoredCookie {
                value: cookie.value,
                expires_at_ms,
            },
        );
    }
    if !had_token {
        return LegacySession::SignedOut;
    }
    let Item::Value(cached) = items.get(SESSION_DATA_KEY) else {
        return LegacySession::Unreadable;
    };
    let Ok(cached) = serde_json::from_str::<LegacySessionData>(&cached) else {
        return LegacySession::Unreadable;
    };
    if cached.user.id.is_empty() {
        return LegacySession::Unreadable;
    }
    let stored = StoredSession {
        version: StoredSession::VERSION,
        lists_key: Some(whisp_mls::generate_storage_key()),
        cookies: jar,
        account: Account {
            id: cached.user.id,
            name: cached.user.name,
            image_url: cached.user.image,
            discord_username: cached.user.discord_username,
        },
    };
    let session_live = timestamp::parse_iso8601_ms(&cached.session.expires_at)
        .is_some_and(|at| u64::try_from(at).unwrap_or(0) > now_ms);
    if !session_live || !stored.has_live_session_token(now) {
        return LegacySession::Expired;
    }
    LegacySession::Live(stored)
}

/// The Expo secure-store contents with `@better-auth/expo` chunking undone.
struct SecureItems {
    values: HashMap<String, String>,
    unreadable: Unreadable,
}

/// Which items exist but could not be read.
enum Unreadable {
    Keys(Vec<String>),
    /// The secure store could not be read at all.
    Everything,
}

enum Item {
    Missing,
    Unreadable,
    Value(String),
}

impl SecureItems {
    fn new(items: &[LegacySecureItem], unreadable: &[String]) -> Self {
        Self {
            values: items
                .iter()
                .map(|item| (item.key.clone(), item.value.clone()))
                .collect(),
            unreadable: Unreadable::Keys(unreadable.to_vec()),
        }
    }

    fn unreadable() -> Self {
        Self {
            values: HashMap::new(),
            unreadable: Unreadable::Everything,
        }
    }

    fn raw(&self, key: &str) -> Item {
        if let Some(value) = self.values.get(key) {
            Item::Value(value.clone())
        } else if match &self.unreadable {
            Unreadable::Keys(keys) => keys.iter().any(|k| k == key),
            Unreadable::Everything => true,
        } {
            Item::Unreadable
        } else {
            Item::Missing
        }
    }

    /// Reassembles chunked values like `storageAdapter.getItem`: a missing
    /// chunk reads as unreadable (a torn write fails closed). An empty base
    /// value is a write interrupted before its chunks were committed.
    fn get(&self, key: &str) -> Item {
        let stored = match self.raw(key) {
            Item::Value(value) if value.is_empty() => return Item::Missing,
            Item::Value(value) => value,
            other => return other,
        };
        let Some(count) = stored.strip_prefix(CHUNK_MARKER) else {
            return Item::Value(stored);
        };
        let Some(count) = count.parse::<usize>().ok().filter(|c| *c >= 1) else {
            return Item::Unreadable;
        };
        let mut value = String::new();
        for index in 0..count {
            match self.raw(&format!("{key}.{index}")) {
                Item::Value(chunk) => value.push_str(&chunk),
                _ => return Item::Unreadable,
            }
        }
        Item::Value(value)
    }
}

struct LegacyPaths {
    documents: PathBuf,
    cache: PathBuf,
    mls: PathBuf,
    receipts: Option<PathBuf>,
}

/// One Expo account directory with an identity manifest.
struct LegacyAccount {
    /// `base64url(user id)`, the directory and key-name suffix.
    name: String,
    user_id: String,
    dir: PathBuf,
}

impl LegacyPaths {
    fn new(install: &LegacyInstall) -> Self {
        let documents = PathBuf::from(&install.document_dir);
        Self {
            mls: documents.join(LEGACY_MLS_DIR),
            documents,
            cache: PathBuf::from(&install.cache_dir),
            receipts: install.send_receipt_dir.as_ref().map(PathBuf::from),
        }
    }

    /// Account directories whose name is a canonical base64url user ID and
    /// that hold a `device.json` (Expo writes the identity before it).
    fn accounts(&self) -> Result<Vec<LegacyAccount>, CoreError> {
        let entries = match fs::read_dir(&self.mls) {
            Ok(entries) => entries,
            Err(error) if error.kind() == io::ErrorKind::NotFound => return Ok(Vec::new()),
            Err(error) => return Err(CoreError::storage("legacy state listing", error)),
        };
        let mut accounts = Vec::new();
        for entry in entries {
            let entry = entry.map_err(|e| CoreError::storage("legacy state listing", e))?;
            let name = entry.file_name().to_string_lossy().into_owned();
            let dir = entry.path();
            let Some(user_id) = user_id(&name) else {
                continue;
            };
            let listing = |e| CoreError::storage("legacy state listing", e);
            if dir.metadata().map_err(listing)?.is_dir()
                && dir.join("device.json").try_exists().map_err(listing)?
            {
                accounts.push(LegacyAccount { name, user_id, dir });
            }
        }
        accounts.sort_by(|a, b| a.name.cmp(&b.name));
        Ok(accounts)
    }

    /// Expo files worth retiring even without an account to import.
    fn has_leftovers(&self) -> bool {
        self.mls.exists()
            || self.documents.join("whisp-encrypted").exists()
            || self.receipts.as_ref().is_some_and(|r| r.exists())
    }
}

/// `app_data_dir/accounts/<account>`, which holds the `mls` root and its lock.
fn account_dir(paths: &AccountPaths) -> Result<PathBuf, CoreError> {
    paths.root.parent().map(Path::to_path_buf).ok_or_else(|| {
        CoreError::storage("legacy account directory", "the account root has no parent")
    })
}

/// Native roots the import may write: one per Expo account, before any
/// marker check (taking an unneeded lease is harmless). Creates their parents,
/// where the lease's lock file lives.
fn native_roots(
    config: &ValidatedConfig,
    install: &LegacyInstall,
) -> Result<Vec<PathBuf>, CoreError> {
    if matches!(read_marker(config)?, Some(Marker::Finished { .. })) {
        return Ok(Vec::new());
    }
    LegacyPaths::new(install)
        .accounts()?
        .into_iter()
        .map(|account| {
            let paths = AccountPaths::new(&config.app_data_dir, &account.user_id);
            fs::create_dir_all(account_dir(&paths)?)
                .map_err(|e| CoreError::storage("legacy account directory creation", e))?;
            Ok(paths.root)
        })
        .collect()
}

/// `base64url(user id)` without padding, as both apps name account state.
fn account_name(user_id: &str) -> String {
    encode_base64(user_id.as_bytes().to_vec())
        .replace('/', "_")
        .replace('+', "-")
        .replace('=', "")
}

/// Inverse of [`account_name`]; `None` unless `name` is its canonical output.
fn user_id(name: &str) -> Option<String> {
    if name.is_empty()
        || !name
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_')
    {
        return None;
    }
    let mut standard = name.replace('-', "+").replace('_', "/");
    while !standard.len().is_multiple_of(4) {
        standard.push('=');
    }
    let id = String::from_utf8(decode_base64(standard).ok()?).ok()?;
    (account_name(&id) == name).then_some(id)
}

fn open_identity(root: &Path, key: &str) -> Result<(), CoreError> {
    let text = fs::read_to_string(root.join("identity.age"))
        .map_err(|e| CoreError::storage("legacy identity read", e))?;
    MlsClient::restore_state(decode_base64(text.trim().to_owned())?, key.to_owned())?;
    Ok(())
}

fn queued_sends(root: &Path) -> u32 {
    fs::read_dir(root.join("sends")).map_or(0, |entries| {
        let count = entries
            .flatten()
            .filter(|e| e.path().join("job.age").is_file())
            .count();
        u32::try_from(count).unwrap_or(u32::MAX)
    })
}

/// Copies regular files and directories, fsyncing each file. Lease lock files
/// and interrupted atomic writes (`*.tmp`) are not state and are skipped.
fn copy_tree(from: &Path, to: &Path) -> io::Result<()> {
    fs::create_dir_all(to)?;
    for entry in fs::read_dir(from)? {
        let entry = entry?;
        let kind = entry.file_type()?;
        let name = entry.file_name();
        let text = name.to_string_lossy();
        let target = to.join(&name);
        if kind.is_dir() {
            copy_tree(&entry.path(), &target)?;
        } else if kind.is_file() && !text.ends_with(".lock") && !text.ends_with(".tmp") {
            let mut source = fs::File::open(entry.path())?;
            let mut options = fs::OpenOptions::new();
            options.write(true).create(true).truncate(true);
            #[cfg(unix)]
            {
                use std::os::unix::fs::OpenOptionsExt;
                options.mode(0o600);
            }
            let mut output = options.open(&target)?;
            io::copy(&mut source, &mut output)?;
            output.flush()?;
            output.sync_all()?;
        }
    }
    sync_dir(to)
}

fn sync_dir(path: &Path) -> io::Result<()> {
    fs::File::open(path)?.sync_all()
}

fn remove_path(path: &Path) -> Result<(), CoreError> {
    let result = match fs::symlink_metadata(path) {
        Err(error) if error.kind() == io::ErrorKind::NotFound => return Ok(()),
        Err(error) => Err(error),
        Ok(meta) if meta.is_dir() => fs::remove_dir_all(path),
        Ok(_) => fs::remove_file(path),
    };
    match result {
        Err(error) if error.kind() != io::ErrorKind::NotFound => {
            Err(CoreError::storage("legacy state removal", error))
        }
        _ => Ok(()),
    }
}

fn marker_path(config: &ValidatedConfig) -> PathBuf {
    config.app_data_dir.join(MARKER_FILE)
}

fn read_marker(config: &ValidatedConfig) -> Result<Option<Marker>, CoreError> {
    match fs::read_to_string(marker_path(config)) {
        Ok(text) => serde_json::from_str(&text).map(Some).map_err(|_| {
            CoreError::storage(
                "legacy import marker read",
                "legacy-import.json is unreadable; delete it to run the import again",
            )
        }),
        Err(error) if error.kind() == io::ErrorKind::NotFound => Ok(None),
        Err(error) => Err(CoreError::storage("legacy import marker read", error)),
    }
}

fn write_marker(config: &ValidatedConfig, marker: &Marker) -> Result<(), CoreError> {
    fs::create_dir_all(&config.app_data_dir)
        .map_err(|e| CoreError::storage("legacy import marker write", e))?;
    let text = serde_json::to_string(marker)
        .map_err(|e| CoreError::storage("legacy import marker encoding", e))?;
    whisp_mls::write_private_file(marker_path(config).to_string_lossy().into_owned(), text)
        .map_err(|e| CoreError::storage("legacy import marker write", e))
}

#[cfg(test)]
#[path = "migration_tests.rs"]
mod tests;
