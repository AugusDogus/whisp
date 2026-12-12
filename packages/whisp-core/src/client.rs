//! `WhispCore`: the one object native apps construct per process.
use crate::{
    Account, AuthProvider, CoreConfig, CoreError, InboxItem, InboxListener, OpenedWhisp,
    OutboxItem, OutboxListener, SecureStore, SendInterruption, SendRequest, SendStep,
    SessionListener, SessionState, SignInRequest, Subscription, TransferOutcome,
    api::Api,
    auth::PendingSignIn,
    config::ValidatedConfig,
    friends::FriendRow,
    inbox::{Delivery, OpenedRecord, ViewTarget},
    listeners::{
        self, CountsChannel, FriendRequestsChannel, FriendsChannel, GroupsChannel, InboxChannel,
        OutboxChannel, SessionChannel,
    },
    secure_store::keys,
    send::TransferReceipt,
    session::read_stored,
    views::Forgotten,
};
use std::{
    collections::{HashMap, HashSet},
    fs,
    path::{Path, PathBuf},
    sync::{Arc, Mutex},
    time::SystemTime,
};

/// This device's registered encryption identity.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct DeviceInfo {
    /// Stable per install and account. Server-side MLS device ID.
    pub device_id: String,
}

/// Shared whisp core. Construct exactly once per process (app delegate /
/// `Application.onCreate` via the AppContainer) and share it with every view
/// model and background worker. All methods are thread-safe.
#[derive(uniffi::Object)]
pub struct WhispCore {
    pub(crate) config: ValidatedConfig,
    pub(crate) api: Api,
    pub(crate) secure_store: Arc<dyn SecureStore>,
    pub(crate) session: Arc<SessionChannel>,
    pub(crate) outbox: Arc<OutboxChannel>,
    pub(crate) inbox: Arc<InboxChannel>,
    pub(crate) friends: Arc<FriendsChannel>,
    pub(crate) friend_requests: Arc<FriendRequestsChannel>,
    pub(crate) groups: Arc<GroupsChannel>,
    /// Per-group unread whisps for `subscribe_group_inbox`, by group ID.
    pub(crate) group_inboxes: Mutex<HashMap<String, crate::groups::GroupInbox>>,
    pub(crate) counts: Arc<CountsChannel>,
    /// The last `friends.list` rows; friend rows are derived from them plus
    /// the inbox and outbox snapshots (`views`).
    pub(crate) friend_rows: Mutex<Option<Vec<FriendRow>>>,
    /// Media kinds of this account's sent whisps, as last saved by
    /// `publish_outbox` (`sent_kinds.rs`).
    pub(crate) sent_kinds: Mutex<crate::sent_kinds::SentKinds>,
    /// Whisps currently handed to a viewer, by delivery ID.
    /// `purge_plaintext` never deletes their plaintext.
    pub(crate) opened: Mutex<HashMap<String, OpenedRecord>>,
    /// Whisps released before they were acknowledged, by delivery ID, so a
    /// late `acknowledge_viewed` still marks them read. Lock after `opened`.
    pub(crate) released: Mutex<HashMap<String, ViewTarget>>,
    /// Serializes view receipt delivery (`receipts.rs`), so concurrent
    /// acknowledgments, releases and refreshes never send a step twice.
    pub(crate) receipt_delivery: tokio::sync::Mutex<()>,
    /// OAuth state cookies between `begin_sign_in` and `complete_sign_in`.
    pub(crate) pending_sign_in: Mutex<Option<PendingSignIn>>,
    /// `(user ID, device ID)` pairs registered with the server in this process.
    pub(crate) registered: Mutex<HashSet<(String, String)>>,
    /// The last `messages.inbox` rows by delivery ID, for `open_whisp`.
    pub(crate) deliveries: Mutex<HashMap<String, Delivery>>,
    /// Deliveries acknowledged in this account epoch (pruned by inbox
    /// refreshes, see `Acknowledged`). Lock it before
    /// `deliveries`; `refresh_inbox` filters these out while holding it, so a
    /// refresh fetched before `acknowledge_viewed` never republishes them.
    pub(crate) acknowledged: Mutex<crate::inbox::Acknowledged>,
    /// Whisps shown whose view receipt could not be saved (a full disk):
    /// consumed for the rest of this process like a pending receipt.
    pub(crate) unrecorded_views: Mutex<HashSet<String>>,
    /// Listed encrypted direct whisps whose media kind a refresh could not
    /// verify on this device; foreground polls do not sync them again.
    pub(crate) unverified: Mutex<HashSet<String>>,
    /// Users blocked or unfriended in this account epoch, in order. Fetches
    /// capture `forget_mark` before their request and drop users forgotten
    /// after it when they publish, so a fetch that raced a block or removal
    /// never brings the user back.
    pub(crate) forgotten: Mutex<Vec<Forgotten>>,
    /// Serializes `prepare_device` runs.
    pub(crate) maintenance: tokio::sync::Mutex<()>,
    /// Incremented by every `reset_account_state`. Operations capture it when
    /// they start and publish or cache results only while it is unchanged
    /// (`in_account`), so a late result never reaches the next account.
    pub(crate) account_epoch: Mutex<u64>,
    /// Serializes every mutation of the stored session (and its publication),
    /// so a late write never resurrects or replaces a newer session.
    pub(crate) session_write: tokio::sync::Mutex<()>,
    /// Test override for Expo's push token exchange URL.
    #[cfg(test)]
    pub(crate) expo_push_token_url: std::sync::OnceLock<String>,
}

#[uniffi::export(async_runtime = "tokio")]
impl WhispCore {
    /// Validates `config` and wires the native secure store. Performs no file,
    /// network, or secure storage I/O, so it is safe during iOS prewarming and
    /// before first unlock.
    #[uniffi::constructor]
    pub fn new(
        config: CoreConfig,
        secure_store: Box<dyn SecureStore>,
    ) -> Result<Arc<Self>, CoreError> {
        let config = ValidatedConfig::validate(&config)?;
        let api = Api::new(
            &config.api_base_url,
            config.trpc_source(),
            &config.auth_callback_scheme,
            config.allow_cleartext,
        );
        Ok(Arc::new(Self {
            config,
            api,
            secure_store: Arc::from(secure_store),
            session: listeners::session_channel(),
            outbox: listeners::outbox_channel(),
            inbox: listeners::inbox_channel(),
            friends: listeners::friends_channel(),
            friend_requests: listeners::friend_requests_channel(),
            groups: listeners::groups_channel(),
            group_inboxes: Mutex::new(HashMap::new()),
            counts: listeners::counts_channel(),
            friend_rows: Mutex::new(None),
            sent_kinds: Mutex::new(crate::sent_kinds::SentKinds::default()),
            opened: Mutex::new(HashMap::new()),
            released: Mutex::new(HashMap::new()),
            receipt_delivery: tokio::sync::Mutex::new(()),
            pending_sign_in: Mutex::new(None),
            registered: Mutex::new(HashSet::new()),
            deliveries: Mutex::new(HashMap::new()),
            acknowledged: Mutex::new(crate::inbox::Acknowledged::default()),
            unrecorded_views: Mutex::new(HashSet::new()),
            unverified: Mutex::new(HashSet::new()),
            forgotten: Mutex::new(Vec::new()),
            maintenance: tokio::sync::Mutex::new(()),
            account_epoch: Mutex::new(0),
            session_write: tokio::sync::Mutex::new(()),
            #[cfg(test)]
            expo_push_token_url: std::sync::OnceLock::new(),
        }))
    }

    // MARK: Observation

    /// Latest session state without I/O. `Unknown` until `restore_session` ran.
    pub fn session_state(&self) -> SessionState {
        self.session.latest().unwrap_or(SessionState::Unknown)
    }

    /// Delivers the current `SessionState` immediately, then every change.
    pub fn subscribe_session(&self, listener: Box<dyn SessionListener>) -> Arc<Subscription> {
        self.session.subscribe(Arc::from(listener))
    }

    /// Delivers the last known outbox snapshot immediately (if any), then
    /// every change. Call `outbox()` to load the first snapshot.
    pub fn subscribe_outbox(&self, listener: Box<dyn OutboxListener>) -> Arc<Subscription> {
        self.outbox.subscribe(Arc::from(listener))
    }

    /// Delivers the last known inbox snapshot immediately (if any), then every
    /// change. Call `refresh_inbox()` to load from the server.
    pub fn subscribe_inbox(&self, listener: Box<dyn InboxListener>) -> Arc<Subscription> {
        self.inbox.subscribe(Arc::from(listener))
    }

    // MARK: Session

    /// Reads the stored session from secure storage (no network) and publishes
    /// `SignedIn` or `SignedOut`. Call at foreground launch, after protected
    /// data becomes available. Fails with `ProtectedDataUnavailable` while locked
    /// (state stays `Unknown`).
    pub async fn restore_session(&self) -> Result<SessionState, CoreError> {
        let _write = self.session_write.lock().await;
        let store = Arc::clone(&self.secure_store);
        let stored = blocking(move || {
            let Some(session) = read_stored(&*store)? else {
                return Ok(None);
            };
            if session.has_live_session_token(SystemTime::now()) {
                return Ok(Some(session.account));
            }
            // Expired locally: Better Auth would reject it anyway.
            store.delete(keys::SESSION.into())?;
            Ok(None)
        })
        .await?;
        let state = match stored {
            Some(account) => SessionState::SignedIn { account },
            None => {
                self.reset_account_state();
                SessionState::SignedOut
            }
        };
        self.session.publish(state.clone());
        Ok(state)
    }

    /// Starts OAuth: asks the server for the provider URL and returns the
    /// browser URL plus callback scheme for the native web auth session.
    pub async fn begin_sign_in(&self, provider: AuthProvider) -> Result<SignInRequest, CoreError> {
        self.begin_sign_in_impl(provider).await
    }

    /// Finishes OAuth from the callback URL the web auth session returned
    /// (`<scheme>://...?cookie=...`). Persists the session, publishes `SignedIn`.
    pub async fn complete_sign_in(&self, callback_url: String) -> Result<Account, CoreError> {
        self.complete_sign_in_impl(callback_url).await
    }

    /// Development only: signs in with an existing Better Auth session cookie
    /// value (`<token>.<signature>`) from a local dev server, skipping OAuth.
    /// Fails with `InvalidInput` unless the config uses
    /// `AllowCleartextForDevelopment` and the API host is loopback,
    /// `localhost`, `10.0.2.2`, or a private network address. Then behaves
    /// like `complete_sign_in`: verifies with `get-session`, persists the
    /// session, publishes `SignedIn` (`SignInFailed` if the server rejects it).
    pub async fn sign_in_with_dev_session(
        &self,
        session_token: String,
    ) -> Result<Account, CoreError> {
        self.sign_in_with_dev_session_impl(session_token).await
    }

    /// Validates the stored session with the server and returns the fresh account.
    /// A 401 clears the session and fails with `Unauthorized`.
    pub async fn current_account(&self) -> Result<Account, CoreError> {
        self.current_account_impl().await
    }

    /// Asks the server to revoke the session (best effort, so signing out
    /// works offline), clears the stored session, and publishes `SignedOut`.
    /// Queued sends stay on disk and resume after the same account signs in again.
    pub async fn sign_out(&self) -> Result<(), CoreError> {
        self.sign_out_impl().await
    }

    // MARK: Device

    /// Creates the local MLS identity if needed, registers the device, and tops
    /// up KeyPackages. Idempotent and coalesced; call after sign-in, on every
    /// foreground activation, and before the first send.
    pub async fn prepare_device(&self) -> Result<DeviceInfo, CoreError> {
        self.prepare_device_impl().await
    }

    /// Shares the keys of whisps this device sent that are still unopened with
    /// recipients' newer devices (a new phone, a reinstall), so those devices
    /// can open them, and forgets keys no recipient needs any more. Returns how
    /// many whisps it shared. Makes no request when this device holds no keys.
    /// Call after `prepare_device` on every foreground activation; a failure
    /// is retried on the next one.
    pub async fn reshare_sent_keys(&self) -> Result<u32, CoreError> {
        self.reshare_sent_keys_impl().await
    }

    // MARK: Sending (foreground)

    /// Copies the capture into a durable job and returns its ID. Then schedule
    /// the native send worker for that job ID.
    pub async fn enqueue_send(&self, request: SendRequest) -> Result<String, CoreError> {
        validate_send_request(&request)?;
        self.enqueue_send_impl(request).await
    }

    /// Reads every persisted job (oldest first) and publishes the snapshot.
    pub async fn outbox(&self) -> Result<Vec<OutboxItem>, CoreError> {
        self.outbox_impl().await
    }

    /// Releases a `Blocked` job after the user acted. Schedule the worker after.
    pub async fn retry_send(&self, job_id: String) -> Result<(), CoreError> {
        self.retry_send_impl(job_id).await
    }

    /// Deletes a `Sent` or `Failed` job and its files. No-op for active jobs.
    pub async fn dismiss_send(&self, job_id: String) -> Result<(), CoreError> {
        self.dismiss_send_impl(job_id).await
    }

    // MARK: Sending (background worker entry points)

    /// Advances one checkpoint of a job and returns the next native action.
    /// Loads the session itself; fails with `ProtectedDataUnavailable` while
    /// locked (reschedule) and `NotSignedIn` after sign-out (stop).
    pub async fn advance_send(&self, job_id: String) -> Result<SendStep, CoreError> {
        self.advance_send_impl(job_id).await
    }

    /// Records a native-side failure (compression, transfer, storage) and
    /// returns the resulting step (`RetryLater` or `Blocked`).
    pub async fn report_send_interruption(
        &self,
        job_id: String,
        reason: SendInterruption,
    ) -> Result<SendStep, CoreError> {
        self.report_send_interruption_impl(job_id, reason).await
    }

    /// Durably records how an `UploadTransfer` ended. Needs no secure storage,
    /// so it works from a background `URLSession` callback while the device is
    /// locked. The next `advance_send` for the job applies it.
    pub fn record_transfer_result(
        &self,
        transfer_tag: String,
        outcome: TransferOutcome,
    ) -> Result<(), CoreError> {
        TransferReceipt::record(&self.config, &transfer_tag, outcome, SystemTime::now())
    }

    // MARK: Receiving

    /// Fetches unread deliveries and publishes the snapshot.
    pub async fn refresh_inbox(&self) -> Result<Vec<InboxItem>, CoreError> {
        self.refresh_inbox_impl().await
    }

    /// Authorizes the delivery, downloads and decrypts it into a private temp file.
    /// Does not mark it read.
    pub async fn open_whisp(&self, delivery_id: String) -> Result<OpenedWhisp, CoreError> {
        self.open_whisp_impl(delivery_id).await
    }

    /// Asks the server again whether `delivery_id`, opened ahead with
    /// `open_whisp`, is still unviewed on this account. Call right before
    /// showing a whisp opened ahead: another of the account's devices may
    /// have viewed it since. On any error it must not be shown, and its
    /// plaintext is already deleted: `AlreadyViewed` means it was viewed;
    /// otherwise it could not be checked, and `open_whisp` opens it again.
    pub async fn confirm_unviewed(&self, delivery_id: String) -> Result<(), CoreError> {
        self.confirm_unviewed_impl(delivery_id).await
    }

    /// Records durably that the whisp was shown, retires its key, and marks
    /// the delivery read. Call once, after the image rendered or the video
    /// became ready to play, before or after `release_whisp`. From the moment
    /// it is recorded the whisp is never opened again on this device. A
    /// `Network` or `Server` error only means the server has not confirmed it
    /// yet: the core keeps retrying on every `refresh_inbox`, also after a
    /// relaunch, so callers need not retry. A `Storage` error means the
    /// receipt could not be saved (a full disk): the whisp still never opens
    /// again in this process, and the server was asked to mark it read.
    pub async fn acknowledge_viewed(&self, delivery_id: String) -> Result<(), CoreError> {
        self.acknowledge_viewed_impl(delivery_id).await
    }

    /// Deletes the plaintext file and, if acknowledged, lets the server clean
    /// up the message. Idempotent, and never loses an acknowledgment that
    /// comes after it. Call when the viewer closes or the app backgrounds.
    pub async fn release_whisp(&self, delivery_id: String) -> Result<(), CoreError> {
        self.release_whisp_impl(delivery_id).await
    }

    /// Deletes plaintext left behind by a crash or force quit, except whisps
    /// currently open in this process. Call once at foreground launch.
    pub fn purge_plaintext(&self) -> Result<(), CoreError> {
        let directory = self.config.plaintext_dir();
        let entries = match fs::read_dir(&directory) {
            Ok(entries) => entries,
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => return Ok(()),
            Err(error) => return Err(CoreError::storage("plaintext directory listing", error)),
        };
        let opened: Vec<PathBuf> = self
            .opened
            .lock()
            .map_err(|_| CoreError::storage("plaintext purge", "open whisp registry is poisoned"))?
            .values()
            .map(|record| record.plaintext.clone())
            .collect();
        for entry in entries {
            let path = entry
                .map_err(|e| CoreError::storage("plaintext directory listing", e))?
                .path();
            if opened.contains(&path) {
                continue;
            }
            remove_path(&path).map_err(|e| CoreError::storage("plaintext removal", e))?;
        }
        Ok(())
    }
}

/// Semantic version of the core library, for diagnostics.
#[uniffi::export]
pub fn core_version() -> String {
    env!("CARGO_PKG_VERSION").into()
}

pub(crate) fn require_absolute(field: &str, path: &str) -> Result<(), CoreError> {
    if Path::new(path).is_absolute() {
        Ok(())
    } else {
        Err(CoreError::input(field, "must be an absolute file path"))
    }
}

fn validate_send_request(request: &SendRequest) -> Result<(), CoreError> {
    require_absolute("source_path", &request.source_path)?;
    if request.recipient_ids.is_empty() || request.recipient_ids.len() > 100 {
        return Err(CoreError::input(
            "recipient_ids",
            "must contain 1 to 100 friend IDs",
        ));
    }
    if request.recipient_ids.iter().any(String::is_empty) {
        return Err(CoreError::input(
            "recipient_ids",
            "must not contain empty IDs",
        ));
    }
    Ok(())
}

fn remove_path(path: &Path) -> std::io::Result<()> {
    let result = if path.is_dir() {
        fs::remove_dir_all(path)
    } else {
        fs::remove_file(path)
    };
    match result {
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => Ok(()),
        other => other,
    }
}

impl WhispCore {
    /// Forgets the previous account's in-memory state, deletes its opened
    /// plaintext, and publishes empty outbox/inbox snapshots, so nothing leaks
    /// across accounts.
    pub(crate) fn reset_account_state(&self) {
        let plaintexts: Vec<PathBuf> = {
            let mut epoch = self.epoch_guard();
            *epoch += 1;
            if let Ok(mut registered) = self.registered.lock() {
                registered.clear();
            }
            if let Ok(mut acknowledged) = self.acknowledged.lock() {
                acknowledged.clear();
            }
            if let Ok(mut deliveries) = self.deliveries.lock() {
                deliveries.clear();
            }
            if let Ok(mut unverified) = self.unverified.lock() {
                unverified.clear();
            }
            if let Ok(mut forgotten) = self.forgotten.lock() {
                forgotten.clear();
            }
            if let Ok(mut released) = self.released.lock() {
                released.clear();
            }
            if let Ok(mut sent_kinds) = self.sent_kinds.lock() {
                *sent_kinds = crate::sent_kinds::SentKinds::default();
            }
            if self.outbox.latest().is_some() {
                self.outbox.publish(Vec::new());
            }
            if self.inbox.latest().is_some() {
                self.inbox.publish(Vec::new());
            }
            self.reset_group_inboxes();
            self.reset_views();
            self.opened
                .lock()
                .map(|mut opened| opened.drain().map(|(_, record)| record.plaintext).collect())
                .unwrap_or_default()
        };
        // Best effort and inline (a few small files, on account changes only):
        // anything left is removed by the next launch's `purge_plaintext`.
        for path in plaintexts {
            let _ = remove_path(&path);
        }
    }

    /// The current account epoch, captured when an operation starts.
    pub(crate) fn account_epoch(&self) -> u64 {
        *self.epoch_guard()
    }

    /// Runs `apply` (caching or publishing a result) only if no account reset
    /// happened since `epoch`; otherwise fails with `AccountChanged`. The epoch
    /// stays locked while `apply` runs, so a reset cannot interleave.
    pub(crate) fn in_account<T>(
        &self,
        epoch: u64,
        operation: &str,
        apply: impl FnOnce() -> Result<T, CoreError>,
    ) -> Result<T, CoreError> {
        let current = self.epoch_guard();
        if *current != epoch {
            return Err(CoreError::AccountChanged {
                operation: operation.into(),
            });
        }
        let result = apply();
        drop(current);
        result
    }

    fn epoch_guard(&self) -> std::sync::MutexGuard<'_, u64> {
        // A plain counter cannot be left inconsistent by a panic.
        self.account_epoch
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner)
    }
}

/// Runs secure-store or file work off the async executor.
pub(crate) async fn blocking<T: Send + 'static>(
    work: impl FnOnce() -> Result<T, CoreError> + Send + 'static,
) -> Result<T, CoreError> {
    tokio::task::spawn_blocking(work)
        .await
        .map_err(|e| CoreError::storage("blocking storage worker", e))?
}

#[cfg(test)]
#[path = "client_tests.rs"]
mod tests;
