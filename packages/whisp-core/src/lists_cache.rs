//! The last visible Friends screen, encrypted with a per-login key. Only
//! list metadata is persisted. Delivery records (URLs and conversation IDs),
//! media and credentials never participate in an offline open.
use crate::{
    CoreError, FriendRequest, GroupSummary, InboxItem, SessionState, WhispCore, client::blocking,
    config::ValidatedConfig, friends::FriendRow, session::StoredSession,
};
use serde::{Deserialize, Serialize};
use std::{
    fs,
    path::Path,
    time::{Duration, SystemTime},
};

const FILE: &str = "inbox-v1.age";
const MAX_BYTES: u64 = 4 * 1024 * 1024;
const RETENTION: Duration = Duration::from_secs(7 * 86_400);

#[derive(Serialize, Deserialize, PartialEq, Eq)]
struct Snapshot {
    origin: String,
    user: String,
    // None is a list we have not loaded yet. An empty list is a real result.
    friends: Option<Vec<FriendRow>>,
    inbox: Option<Vec<InboxItem>>,
    groups: Option<Vec<GroupSummary>>,
    requests: Option<Vec<FriendRequest>>,
}

impl Snapshot {
    fn load(config: &ValidatedConfig, user: &str, key: String) -> Option<Self> {
        let path = config.cache_dir.join(FILE);
        let metadata = path.metadata().ok()?;
        if metadata.len() > MAX_BYTES || metadata.modified().ok()?.elapsed().ok()? > RETENTION {
            return None;
        }
        let bytes = whisp_mls::decode_base64(fs::read_to_string(path).ok()?).ok()?;
        let text = whisp_mls::open_local(bytes, key).ok()?;
        let rows: Self = serde_json::from_str(&text).ok()?;
        (rows.user == user && rows.origin == config.api_base_url).then_some(rows)
    }

    fn save(&self, directory: &Path, key: String) -> Result<(), CoreError> {
        let text = serde_json::to_string(self)
            .map_err(|error| CoreError::storage("inbox cache serialization", error))?;
        let sealed = whisp_mls::encode_base64(whisp_mls::seal_local(text, key)?);
        if sealed.len() as u64 > MAX_BYTES {
            return Err(CoreError::storage("inbox cache", "snapshot is too large"));
        }
        fs::create_dir_all(directory)
            .map_err(|error| CoreError::storage("inbox cache directory", error))?;
        // A disposable cache: `load` treats an unreadable file as a miss, so a
        // crash before the data reaches storage costs only a cold start.
        whisp_mls::write_disposable_private_file(
            directory.join(FILE).to_string_lossy().into_owned(),
            sealed,
        )?;
        Ok(())
    }
}

pub(crate) struct ListsCache {
    key: String,
    last: Option<Snapshot>,
}

impl WhispCore {
    /// Serialize cache replacement with saves, including an old session's
    /// in-flight write. A failed unlink is harmless once the key is gone.
    pub(crate) async fn replace_lists_cache(&self, key: Option<String>) {
        let mut cache = self.lists_cache.lock().await;
        let file = self.config.cache_dir.join(FILE);
        let _ = blocking(move || {
            let _ = fs::remove_file(file);
            Ok(())
        })
        .await;
        *cache = key.map(|key| ListsCache { key, last: None });
    }

    /// Starts saving under this login's `key` unless one is in use, keeping
    /// the snapshot already on disk (it is sealed with this key).
    pub(crate) async fn adopt_lists_key(&self, key: Option<String>) {
        let mut cache = self.lists_cache.lock().await;
        if cache.is_none() {
            *cache = key.map(|key| ListsCache { key, last: None });
        }
    }

    /// Persist list changes in publication order, skipping unchanged polls.
    /// Outbox overrides come from the durable send journal, never this cache.
    pub(crate) async fn update_lists<T>(
        &self,
        epoch: u64,
        operation: &str,
        update: impl FnOnce() -> Result<T, CoreError>,
    ) -> Result<T, CoreError> {
        // The blocking writer owns this guard through rename even if the
        // caller cancels its future. A subsequent update always wins.
        let mut cache = self.lists_cache.lock_owned().await;
        let result = self.in_account(epoch, operation, || {
            let result = update()?;
            self.lists_updated();
            Ok(result)
        })?;
        let Some(active) = cache.as_ref() else {
            return Ok(result);
        };
        let SessionState::SignedIn { account } = self.session_state() else {
            return Ok(result);
        };
        let rows = Snapshot {
            origin: self.config.api_base_url.clone(),
            user: account.id,
            friends: self.friend_rows.lock().ok().and_then(|rows| rows.clone()),
            inbox: self.inbox.latest(),
            groups: self.groups.latest(),
            requests: self.friend_requests.latest(),
        };
        if active.last.as_ref() != Some(&rows) {
            let directory = self.config.cache_dir.clone();
            // Caching is optional. If storage runs out, discard the old rows
            // rather than resurrecting an unread whisp or a removed friend.
            let _ = blocking(move || {
                if let Some(active) = cache.as_mut() {
                    if let Err(error) = rows.save(&directory, active.key.clone()) {
                        active.last = None;
                        let _ = fs::remove_file(directory.join(FILE));
                        return Err(error);
                    }
                    active.last = Some(rows);
                }
                Ok(())
            })
            .await;
        }
        Ok(result)
    }

    /// Replay only on a cold start. The readers already subscribe to these
    /// channels, so a live refresh can replace the rows in place.
    pub(crate) async fn restore_lists(&self, session: &StoredSession) {
        let Some(key) = session.lists_key.clone() else {
            return;
        };
        let mut cache = self.lists_cache.lock().await;
        let active = cache.insert(ListsCache {
            key: key.clone(),
            last: None,
        });
        let config = self.config.clone();
        let id = session.account.id.clone();
        let Ok(Some(mut rows)) = blocking(move || Ok(Snapshot::load(&config, &id, key))).await
        else {
            return;
        };
        // A kill after recording a receipt can leave a pre-view snapshot.
        // If the receipts cannot be read, wait for a live listing instead.
        let Ok(pending) = self
            .pending_receipts(&session.active(SystemTime::now()))
            .await
        else {
            return;
        };
        if let Some(items) = &mut rows.inbox {
            items.retain(|item| !pending.contains(&item.delivery_id));
        }
        // Session listeners must see SignedIn before any account data.
        self.session.publish(SessionState::SignedIn {
            account: session.account.clone(),
        });
        if let Some(items) = &rows.inbox {
            self.inbox.publish(items.clone());
        }
        if let Some(groups) = &rows.groups {
            self.groups.publish(groups.clone());
        }
        if let Some(requests) = &rows.requests {
            self.friend_requests.publish(requests.clone());
        }
        if let Some(friends) = &rows.friends {
            let _ = self.store_friend_rows(friends.clone());
        }
        self.publish_views();
        self.lists_updated();
        if pending.is_empty() {
            active.last = Some(rows);
        }
    }
}
