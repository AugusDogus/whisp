//! Ephemeral, post-quantum encrypted 2-minute local replay cache.
//!
//! Server media is still deleted on first view (`cleanupIfAllRead`). When a
//! friend allows replays (`allow_replays == true`), `release_whisp` re-encrypts
//! the viewed plaintext into `<cache_dir>/whisp-replay/<id>.age` using a fresh
//! `mlkem768x25519` key held only in `WhispCore` RAM. Cold starts, sign-outs,
//! account switches, blocks, or the 2-minute timer drop the key and delete the
//! ciphertext. Replaying calls `messages.replay` on the server first so offline
//! or duplicate replays are impossible and the sender is always notified once.
use crate::{
    CoreError, MediaKind, OpenedWhisp, ReplaysListener, Subscription, WhispCore,
    client::blocking,
    inbox::{OpenMode, OpenedRecord, plaintext_name},
};
use serde_json::{Value, json};
use std::{
    collections::HashMap,
    fs,
    path::{Path, PathBuf},
    sync::Arc,
    time::{Duration, SystemTime},
};

/// Recipients can replay a direct whisp batch once within 2 minutes of opening.
pub(crate) const REPLAY_WINDOW: Duration = Duration::from_secs(120);
/// Consecutive opens from the same friend within 60 seconds share one batch.
pub(crate) const BATCH_GAP: Duration = Duration::from_secs(60);

/// A friend whose most recently opened direct whisp(s) can still be replayed.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ReplayableFriend {
    pub sender_id: String,
    pub count: u32,
    /// `None` when the batch mixes photos and videos.
    pub media_kind: Option<MediaKind>,
    pub opened_at: SystemTime,
    pub expires_at: SystemTime,
    /// True after the user holds the friend row to reload the whisp(s).
    pub loaded: bool,
}

#[derive(Clone)]
pub(crate) struct ReplayEntry {
    pub delivery_id: String,
    pub message_id: String,
    pub sender_id: String,
    pub media_kind: MediaKind,
    pub duration_ms: Option<u64>,
    pub ciphertext_path: PathBuf,
    pub key: String,
    pub opened_at: SystemTime,
}

#[derive(Clone)]
struct ReplayBatch {
    sender_id: String,
    entries: Vec<ReplayEntry>,
    opened_at: SystemTime,
    expires_at: SystemTime,
    loaded: bool,
}

impl ReplayBatch {
    fn summary(&self) -> ReplayableFriend {
        let mut kind: Option<MediaKind> = None;
        let mut mixed = false;
        for entry in &self.entries {
            match kind {
                None => kind = Some(entry.media_kind),
                Some(existing) if existing != entry.media_kind => mixed = true,
                Some(_) => {}
            }
        }
        ReplayableFriend {
            sender_id: self.sender_id.clone(),
            count: u32::try_from(self.entries.len()).unwrap_or(u32::MAX),
            media_kind: if mixed { None } else { kind },
            opened_at: self.opened_at,
            expires_at: self.expires_at,
            loaded: self.loaded,
        }
    }

    fn paths(&self) -> Vec<PathBuf> {
        self.entries
            .iter()
            .map(|entry| entry.ciphertext_path.clone())
            .collect()
    }
}

#[derive(Default)]
pub(crate) struct ReplayStore {
    batches: HashMap<String, ReplayBatch>,
}

impl ReplayStore {
    pub(crate) fn prune_expired(&mut self, now: SystemTime) -> Vec<PathBuf> {
        let mut removed = Vec::new();
        self.batches.retain(|_, batch| {
            if now >= batch.expires_at {
                removed.extend(batch.paths());
                false
            } else {
                true
            }
        });
        removed
    }

    pub(crate) fn record(&mut self, entry: ReplayEntry, now: SystemTime) -> Vec<PathBuf> {
        let mut removed = self.prune_expired(now);
        let sender_id = entry.sender_id.clone();
        if let Some(existing) = self.batches.get_mut(&sender_id) {
            let within_gap = now
                .duration_since(existing.opened_at)
                .map_or(true, |elapsed| elapsed <= BATCH_GAP);
            if !existing.loaded && within_gap && now < existing.expires_at {
                if !existing
                    .entries
                    .iter()
                    .any(|item| item.delivery_id == entry.delivery_id)
                {
                    existing.entries.push(entry);
                }
                return removed;
            }
            removed.extend(existing.paths());
        }
        let opened_at = entry.opened_at;
        let expires_at = opened_at + REPLAY_WINDOW;
        self.batches.insert(
            sender_id.clone(),
            ReplayBatch {
                sender_id,
                entries: vec![entry],
                opened_at,
                expires_at,
                loaded: false,
            },
        );
        removed
    }

    pub(crate) fn arm(&mut self, sender_id: &str, now: SystemTime) -> (bool, Vec<PathBuf>) {
        let removed = self.prune_expired(now);
        let armed = match self.batches.get_mut(sender_id) {
            Some(batch) if now < batch.expires_at => {
                batch.loaded = true;
                true
            }
            _ => false,
        };
        (armed, removed)
    }

    fn peek(&mut self, sender_id: &str, now: SystemTime) -> (Option<ReplayBatch>, Vec<PathBuf>) {
        let removed = self.prune_expired(now);
        let batch = self
            .batches
            .get(sender_id)
            .filter(|batch| now < batch.expires_at)
            .cloned();
        (batch, removed)
    }

    fn take_matching(&mut self, sender_id: &str, delivery_ids: &[String]) -> Option<ReplayBatch> {
        let matches = self.batches.get(sender_id).is_some_and(|batch| {
            batch.entries.len() == delivery_ids.len()
                && batch
                    .entries
                    .iter()
                    .zip(delivery_ids)
                    .all(|(entry, id)| entry.delivery_id == *id)
        });
        if matches {
            self.batches.remove(sender_id)
        } else {
            None
        }
    }

    pub(crate) fn forget_sender(&mut self, sender_id: &str) -> Vec<PathBuf> {
        self.batches
            .remove(sender_id)
            .map(|batch| batch.paths())
            .unwrap_or_default()
    }

    pub(crate) fn clear(&mut self) -> Vec<PathBuf> {
        self.batches
            .drain()
            .flat_map(|(_, batch)| batch.paths())
            .collect()
    }

    pub(crate) fn active_paths(&self) -> Vec<PathBuf> {
        self.batches.values().flat_map(ReplayBatch::paths).collect()
    }

    pub(crate) fn snapshot(&self, now: SystemTime) -> Vec<ReplayableFriend> {
        let mut items: Vec<_> = self
            .batches
            .values()
            .filter(|batch| now < batch.expires_at)
            .map(ReplayBatch::summary)
            .collect();
        items.sort_by(|a, b| a.sender_id.cmp(&b.sender_id));
        items
    }
}

#[whisp_core_macros::export]
impl WhispCore {
    /// Friends whose most recently opened direct whisp(s) are still within the
    /// 2-minute replay window.
    pub fn replayable_friends(&self) -> Vec<ReplayableFriend> {
        let now = SystemTime::now();
        let (items, removed) = match self.replay_store.lock() {
            Ok(mut store) => {
                let removed = store.prune_expired(now);
                let items = store.snapshot(now);
                (items, removed)
            }
            Err(_) => return Vec::new(),
        };
        if !removed.is_empty() {
            self.replays.publish(items.clone());
            remove_files_best_effort(removed);
        }
        items
    }

    /// Delivers the current replayable friends immediately, then every change
    /// (new opens, hold-to-reload, consumed replays, and 2-minute expiries).
    pub fn subscribe_replays(&self, listener: Box<dyn ReplaysListener>) -> Arc<Subscription> {
        self.replays.subscribe(Arc::from(listener))
    }

    /// Arms a friend's replayable batch ("Hold to replay") so the row turns
    /// into a tappable unread-style row. Returns `false` if the 2-minute window
    /// already expired.
    pub fn arm_replay(&self, sender_id: String) -> Result<bool, CoreError> {
        if sender_id.trim().is_empty() {
            return Err(CoreError::input("sender_id", "must not be empty"));
        }
        let now = SystemTime::now();
        let (armed, snapshot, removed) = {
            let mut store = self.replay_store.lock().map_err(|_| poisoned())?;
            let (armed, removed) = store.arm(&sender_id, now);
            let snapshot = store.snapshot(now);
            (armed, snapshot, removed)
        };
        self.replays.publish(snapshot);
        remove_files_best_effort(removed);
        Ok(armed)
    }

    /// Authorizes a single replay with the server (`messages.replay`), notifies
    /// the sender once for the batch, decrypts the local PQ-encrypted copies to
    /// temporary viewing files, and deletes the encrypted cache files.
    pub async fn open_replay(&self, sender_id: String) -> Result<Vec<OpenedWhisp>, CoreError> {
        if sender_id.trim().is_empty() {
            return Err(CoreError::input("sender_id", "must not be empty"));
        }
        let epoch = self.account_epoch();
        let session = self.active_session().await?;
        let now = SystemTime::now();
        let (batch, expired_paths, snapshot) = {
            let mut store = self.replay_store.lock().map_err(|_| poisoned())?;
            let (batch, removed) = store.peek(&sender_id, now);
            let snapshot = store.snapshot(now);
            (batch, removed, snapshot)
        };
        if !expired_paths.is_empty() {
            self.replays.publish(snapshot);
            remove_files_async(expired_paths).await;
        }
        let Some(batch) = batch else {
            return Err(CoreError::NotFound {
                what: "Replay window".into(),
            });
        };
        let delivery_ids: Vec<String> = batch
            .entries
            .iter()
            .map(|entry| entry.delivery_id.clone())
            .collect();

        // Authorize and notify the sender on the server BEFORE decrypting any
        // local ciphertext so offline or duplicate replays are impossible.
        let response = self
            .api
            .mutate::<Value>(
                &session.cookie,
                "messages.replay",
                json!({ "deliveryIds": delivery_ids }),
            )
            .await;
        if let Err(error) = self.authorized(&session, response).await {
            if is_permanent_replay_rejection(&error) {
                self.evict_replay_batch(&sender_id, &delivery_ids).await;
            }
            return Err(error);
        }

        // Server authorized the replay: consume the local batch once.
        let consumed = {
            let mut store = self.replay_store.lock().map_err(|_| poisoned())?;
            let taken = store.take_matching(&sender_id, &delivery_ids);
            let snapshot = store.snapshot(SystemTime::now());
            (taken, snapshot)
        };
        self.replays.publish(consumed.1);
        let Some(batch) = consumed.0 else {
            return Err(CoreError::NotFound {
                what: "Replay window".into(),
            });
        };

        let plaintext_dir = self.config.plaintext_dir();
        let entries = batch.entries;
        let decrypted = blocking(move || decrypt_batch(&plaintext_dir, &entries)).await?;

        let mut whisps = Vec::with_capacity(decrypted.len());
        let register = self.in_account(epoch, "opening a replay", || {
            let mut opened = self.opened.lock().map_err(|_| poisoned())?;
            for (whisp, plaintext) in &decrypted {
                opened.insert(
                    whisp.delivery_id.clone(),
                    OpenedRecord {
                        plaintext: plaintext.clone(),
                        mode: OpenMode::Replay {
                            user_id: session.account.id.clone(),
                            whisp: whisp.clone(),
                        },
                    },
                );
                whisps.push(whisp.clone());
            }
            drop(opened);
            self.mark_received_replayed(&sender_id);
            Ok(())
        });
        if let Err(error) = register {
            let paths = decrypted.into_iter().map(|(_, path)| path).collect();
            remove_files_async(paths).await;
            return Err(error);
        }
        Ok(whisps)
    }
}

impl WhispCore {
    /// Re-encrypts a viewed direct plaintext into `<cache_dir>/whisp-replay/`
    /// with a fresh RAM-only PQ key and registers it in the 2-minute replay store.
    pub(crate) async fn cache_for_replay(
        &self,
        epoch: u64,
        whisp: &OpenedWhisp,
        plaintext: &Path,
        opened_at: SystemTime,
    ) {
        let now = SystemTime::now();
        let expires_at = opened_at + REPLAY_WINDOW;
        if now >= expires_at {
            return;
        }
        let replay_dir = self.config.replay_dir();
        let ciphertext_path = replay_dir.join(format!("{}.age", whisp_mls::new_id()));
        let input = plaintext.to_path_buf();
        let output = ciphertext_path.clone();
        let encrypted = blocking(move || {
            fs::create_dir_all(&replay_dir)
                .map_err(|e| CoreError::storage("replay cache directory", e))?;
            whisp_mls::encrypt_attachment_pq_sync(
                input.to_string_lossy().into_owned(),
                output.to_string_lossy().into_owned(),
            )
            .map_err(CoreError::from)
        })
        .await;
        let Ok(key) = encrypted else {
            let _ = remove_files_async(vec![ciphertext_path]).await;
            return;
        };
        let entry = ReplayEntry {
            delivery_id: whisp.delivery_id.clone(),
            message_id: whisp.message_id.clone(),
            sender_id: whisp.sender_id.clone(),
            media_kind: whisp.media_kind,
            duration_ms: whisp.duration_ms,
            ciphertext_path: ciphertext_path.clone(),
            key,
            opened_at,
        };
        let recorded = self.in_account(epoch, "caching replay", || {
            let mut store = self.replay_store.lock().map_err(|_| poisoned())?;
            let removed = store.record(entry, SystemTime::now());
            let snapshot = store.snapshot(SystemTime::now());
            drop(store);
            self.replays.publish(snapshot);
            Ok(removed)
        });
        match recorded {
            Ok(removed) => {
                if !removed.is_empty() {
                    remove_files_async(removed).await;
                }
                self.schedule_replay_expiry(expires_at);
            }
            Err(_) => {
                remove_files_async(vec![ciphertext_path]).await;
            }
        }
    }

    /// Drops any cached replay batch for `user_id` (used when blocking/unfriending).
    pub(crate) fn forget_replay_sender(&self, user_id: &str) {
        let (removed, snapshot) = match self.replay_store.lock() {
            Ok(mut store) => {
                let removed = store.forget_sender(user_id);
                let snapshot = store.snapshot(SystemTime::now());
                (removed, snapshot)
            }
            Err(_) => return,
        };
        if !removed.is_empty() {
            self.replays.publish(snapshot);
            remove_files_best_effort(removed);
        }
    }

    /// Clears all replay state and returns ciphertext paths to remove.
    /// Must be called under `account_epoch` in `reset_account_state`.
    pub(crate) fn reset_replays(&self) -> Vec<PathBuf> {
        let removed = self
            .replay_store
            .lock()
            .map(|mut store| store.clear())
            .unwrap_or_default();
        if self.replays.latest().is_some() {
            self.replays.publish(Vec::new());
        }
        removed
    }

    fn schedule_replay_expiry(&self, expires_at: SystemTime) {
        let Some(weak) = Some(self.this.clone()) else {
            return;
        };
        let Ok(runtime) = tokio::runtime::Handle::try_current() else {
            return;
        };
        let delay = expires_at
            .duration_since(SystemTime::now())
            .unwrap_or_default()
            .saturating_add(Duration::from_millis(250));
        drop(runtime.spawn(async move {
            tokio::time::sleep(delay).await;
            let Some(core) = weak.upgrade() else {
                return;
            };
            let (removed, snapshot) = match core.replay_store.lock() {
                Ok(mut store) => {
                    let now = SystemTime::now();
                    let removed = store.prune_expired(now);
                    let snapshot = store.snapshot(now);
                    (removed, snapshot)
                }
                Err(_) => return,
            };
            if !removed.is_empty() {
                core.replays.publish(snapshot);
                remove_files_async(removed).await;
            }
        }));
    }

    async fn evict_replay_batch(&self, sender_id: &str, delivery_ids: &[String]) {
        let (removed, snapshot) = match self.replay_store.lock() {
            Ok(mut store) => {
                let removed = store
                    .take_matching(sender_id, delivery_ids)
                    .map(|batch| batch.paths())
                    .unwrap_or_default();
                let snapshot = store.snapshot(SystemTime::now());
                (removed, snapshot)
            }
            Err(_) => return,
        };
        self.replays.publish(snapshot);
        if !removed.is_empty() {
            remove_files_async(removed).await;
        }
    }
}

fn decrypt_batch(
    plaintext_dir: &Path,
    entries: &[ReplayEntry],
) -> Result<Vec<(OpenedWhisp, PathBuf)>, CoreError> {
    fs::create_dir_all(plaintext_dir)
        .map_err(|e| CoreError::storage("plaintext directory creation", e))?;
    let mut output = Vec::with_capacity(entries.len());
    let mut result: Result<(), CoreError> = Ok(());
    for entry in entries {
        if result.is_ok() {
            let plaintext = plaintext_dir.join(plaintext_name(entry.media_kind));
            match whisp_mls::decrypt_attachment_sync(
                entry.ciphertext_path.to_string_lossy().into_owned(),
                plaintext.to_string_lossy().into_owned(),
                entry.key.clone(),
            ) {
                Ok(()) => {
                    output.push((
                        OpenedWhisp {
                            delivery_id: entry.delivery_id.clone(),
                            message_id: entry.message_id.clone(),
                            sender_id: entry.sender_id.clone(),
                            media_kind: entry.media_kind,
                            plaintext_path: plaintext.to_string_lossy().into_owned(),
                            duration_ms: entry.duration_ms,
                            group_id: None,
                        },
                        plaintext,
                    ));
                }
                Err(error) => {
                    let _ = fs::remove_file(&plaintext);
                    result = Err(CoreError::from(error));
                }
            }
        }
        // Always delete the encrypted replay cache file after consumption.
        let _ = fs::remove_file(&entry.ciphertext_path);
    }
    if let Err(error) = result {
        for (_, plaintext) in output {
            let _ = fs::remove_file(plaintext);
        }
        return Err(error);
    }
    Ok(output)
}

fn is_permanent_replay_rejection(error: &CoreError) -> bool {
    matches!(
        error,
        CoreError::Server {
            status: 400 | 403 | 404 | 409 | 412,
            ..
        }
    )
}

fn remove_files_best_effort(paths: Vec<PathBuf>) {
    if paths.is_empty() {
        return;
    }
    if let Ok(runtime) = tokio::runtime::Handle::try_current() {
        drop(runtime.spawn_blocking(move || {
            for path in paths {
                let _ = fs::remove_file(path);
            }
        }));
    } else {
        for path in paths {
            let _ = fs::remove_file(path);
        }
    }
}

async fn remove_files_async(paths: Vec<PathBuf>) {
    if paths.is_empty() {
        return;
    }
    let _ = blocking(move || {
        for path in paths {
            let _ = fs::remove_file(path);
        }
        Ok(())
    })
    .await;
}

fn poisoned() -> CoreError {
    CoreError::storage("replay cache", "the in-memory replay cache is poisoned")
}

#[cfg(test)]
#[path = "replay_tests.rs"]
mod tests;
