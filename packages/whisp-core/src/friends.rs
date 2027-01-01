//! Friends, friend requests, user search, and streaks (`friends.*` tRPC),
//! with the behavior of the removed Expo app (`apps/expo/src/components/add-friends-panel.tsx`,
//! `hooks/useFriendRows.ts`, and `hooks/useRemoveFriend.ts` in git history).
use crate::{
    CoreError, FriendRequestsListener, FriendsListener, MediaKind, Subscription, WhispCore,
};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use std::{sync::Arc, time::SystemTime};

mod timeline;
use timeline::Marker;
pub use timeline::{FriendHistoryEntry, FriendHistoryPage, HistoryFilter};

/// Totals belong to the current friendship, independent of receipt expiry.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FriendshipStats {
    pub since: SystemTime,
    pub sent: u32,
    pub received: u32,
    pub best_streak: u32,
}

/// A friend row: profile, streak, and the latest exchange with this friend.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct Friend {
    /// User ID. Pass it in `SendRequest::recipient_ids`.
    pub id: String,
    pub name: String,
    pub image_url: Option<String>,
    /// Current streak in days; 0 when no streak is shown (below 3 days or lapsed).
    pub streak: u32,
    /// Discord user ID, for profile links.
    #[uniffi(default)]
    pub discord_id: Option<String>,
    /// Set while the streak is at risk: it ends at this instant unless both
    /// friends send a whisp first. Show the remaining time (hourglass).
    #[uniffi(default)]
    pub streak_expires_at: Option<SystemTime>,
    /// Both friends sent a whisp today (UTC), so the streak is safe today.
    #[uniffi(default)]
    pub both_sent_today: bool,
    /// Unread direct whisps from this friend in the current inbox snapshot.
    #[uniffi(default)]
    pub unread_count: u32,
    /// The latest exchange with this friend, combining the server's last
    /// activity, the inbox, and this device's outbox. `None` when nothing was
    /// exchanged yet.
    #[uniffi(default)]
    pub activity: Option<FriendActivity>,
    /// False for friends on app versions that cannot receive whisps yet (no
    /// active encryption device). Label them "Needs update" and keep them out
    /// of the send picker; a send to them would skip them.
    #[uniffi(default = true)]
    pub encryption_ready: bool,
    /// Older snapshots and servers don't include the friendship summary.
    #[uniffi(default)]
    pub stats: Option<FriendshipStats>,
}

/// The friend row status (Expo `lastMessageStatus` plus the outbox override).
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum FriendActivity {
    /// A whisp to this friend is queued on this device.
    Sending {
        media_kind: MediaKind,
        state: PendingSendState,
    },
    /// The latest whisp to this friend failed permanently on this device, or
    /// was sent without them (`RecipientUpdateRequired`: they cannot receive
    /// encrypted whisps until they update whisp).
    SendFailed {
        media_kind: MediaKind,
        failure: crate::FailureReason,
    },
    /// The latest exchange was a whisp you sent.
    Sent {
        media_kind: Option<MediaKind>,
        at: SystemTime,
        /// The friend opened it.
        opened: bool,
        /// The friend replayed it.
        #[uniffi(default = false)]
        replayed: bool,
    },
    /// The latest exchange was a whisp you received.
    Received {
        /// `None` when the type is not verified yet (render a generic tile).
        media_kind: Option<MediaKind>,
        at: SystemTime,
        /// Still unread (tap to open). `false` once you opened it.
        unread: bool,
        /// You replayed it.
        #[uniffi(default = false)]
        replayed: bool,
    },
}

/// `friends.list` `lastSentDelivery`.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) enum SentDelivery {
    /// The device that sent it shares its key when whisp next runs there.
    Waiting,
    /// Nothing can share its key any more.
    Undeliverable,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum PendingSendState {
    /// Uploading for the first time.
    Uploading,
    /// Uploaded, but none of the friend's devices can open it yet (they set
    /// up a new phone, for example). The device that sent it shares its key
    /// the next time whisp runs there (`reshare_sent_keys`). Show it as
    /// still sending.
    Delivering,
    /// Waiting for an automatic retry after a transient failure.
    Retrying,
    /// Needs user action (`OutboxStatus::Blocked`).
    Blocked,
}

/// A `searchUsers` match. Search is by exact Discord username (case-insensitive).
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct UserSearchResult {
    pub id: String,
    pub name: String,
    pub image_url: Option<String>,
    pub relationship: Relationship,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum Relationship {
    /// Offer "Add friend".
    None,
    /// Already friends.
    Friend,
    /// A pending request exists in either direction. The server does not say
    /// which; check `friend_requests()` for incoming ones.
    RequestPending,
}

/// A pending incoming friend request.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct FriendRequest {
    /// Pass to `accept_friend_request` / `decline_friend_request`.
    pub request_id: String,
    pub from_user_id: String,
    pub from_name: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct FriendResponse {
    #[serde(flatten)]
    row: FriendRow,
    last_receipt: Option<Marker>,
}

/// Listed rows whose latest receipt icon is not verified yet.
#[derive(Default)]
pub(crate) struct PendingMarkers(Vec<(FriendRow, Marker)>);

/// A `friends.list` row (superjson dates decoded to Unix ms).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct FriendRow {
    pub id: String,
    pub name: String,
    pub image: Option<String>,
    pub friends_since: Option<i64>,
    pub sent: Option<u32>,
    pub received: Option<u32>,
    pub best_streak: Option<u32>,
    #[serde(default)]
    pub discord_id: Option<String>,
    #[serde(default)]
    pub streak: u32,
    #[serde(default)]
    pub should_show_streak: bool,
    #[serde(default)]
    pub both_sent_today: bool,
    #[serde(default)]
    pub is_streak_at_risk: bool,
    #[serde(default)]
    pub streak_day_ends_at: Option<i64>,
    #[serde(default)]
    pub last_activity_timestamp: Option<i64>,
    #[serde(default)]
    pub partner_last_activity_timestamp: Option<i64>,
    #[serde(default)]
    pub last_sent_opened: Option<bool>,
    #[serde(default)]
    pub last_sent_replayed: Option<bool>,
    #[serde(default)]
    pub last_received_replayed: Option<bool>,
    /// Set while none of the friend's devices can open the last whisp you
    /// sent them (`MlsReadability.sent`). Older servers omit it.
    #[serde(default)]
    pub last_sent_delivery: Option<SentDelivery>,
    #[serde(default)]
    pub last_mime_type: Option<String>,
    /// Never persist the marker or its decrypted type in list snapshots.
    #[serde(skip)]
    pub receipt_kind: Option<MediaKind>,
    #[serde(default)]
    pub last_message_id: Option<String>,
    /// Older servers omit it; treat everyone as reachable, as they did.
    #[serde(default = "encryption_ready_by_default")]
    pub encryption_ready: bool,
}

fn encryption_ready_by_default() -> bool {
    true
}

impl FriendRow {
    /// Profile and streak fields; `views` adds unread counts and activity.
    pub(crate) fn base(&self) -> Friend {
        // Mirrors the Expo list: a streak is only displayed when the server says so.
        let streak = if self.should_show_streak {
            self.streak
        } else {
            0
        };
        Friend {
            id: self.id.clone(),
            name: self.name.clone(),
            image_url: self.image.clone(),
            streak,
            discord_id: self.discord_id.clone(),
            streak_expires_at: self
                .is_streak_at_risk
                .then_some(self.streak_day_ends_at)
                .flatten()
                .map(crate::timestamp::system_time),
            both_sent_today: self.both_sent_today,
            unread_count: 0,
            activity: None,
            encryption_ready: self.encryption_ready,
            stats: self.friends_since.map(|since| FriendshipStats {
                since: crate::timestamp::system_time(since),
                sent: self.sent.unwrap_or_default(),
                received: self.received.unwrap_or_default(),
                best_streak: self.best_streak.unwrap_or_default(),
            }),
        }
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct SearchRow {
    id: String,
    name: String,
    image: Option<String>,
    #[serde(default)]
    is_friend: bool,
    #[serde(default)]
    has_pending_request: bool,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct RequestRow {
    request_id: String,
    from_user: RequestUser,
}

#[derive(Deserialize)]
struct RequestUser {
    id: String,
    name: String,
}

/// `{ ok: boolean }` mutation results.
#[derive(Deserialize)]
pub(crate) struct OkResponse {
    pub ok: bool,
}

#[whisp_core_macros::export]
impl WhispCore {
    /// Fetches `friends.list`, publishes the friend rows to `subscribe_friends`
    /// listeners, and returns them (server order).
    pub async fn friends(&self) -> Result<Vec<Friend>, CoreError> {
        self.friends_impl().await
    }

    /// Delivers the last friend rows immediately (if any), then every change.
    /// Rows also change when the inbox or outbox changes.
    pub fn subscribe_friends(&self, listener: Box<dyn FriendsListener>) -> Arc<Subscription> {
        self.friends.subscribe(Arc::from(listener))
    }

    /// Finds users by exact Discord username (case-insensitive), excluding
    /// yourself, blocked accounts, and suspended accounts. `query` is trimmed
    /// and must be 1 to 64 characters.
    pub async fn search_users(&self, query: String) -> Result<Vec<UserSearchResult>, CoreError> {
        let query = query.trim();
        if query.is_empty() || query.encode_utf16().count() > 64 {
            return Err(CoreError::input("query", "must be 1 to 64 characters"));
        }
        let session = self.active_session().await?;
        let rows = self
            .api
            .query::<Vec<SearchRow>>(
                &session.cookie,
                "friends.searchUsers",
                Some(json!({"query": query})),
            )
            .await;
        let rows = self.authorized(&session, rows).await?;
        Ok(rows
            .into_iter()
            .map(|row| UserSearchResult {
                id: row.id,
                name: row.name,
                image_url: row.image,
                relationship: if row.is_friend {
                    Relationship::Friend
                } else if row.has_pending_request {
                    Relationship::RequestPending
                } else {
                    Relationship::None
                },
            })
            .collect())
    }

    /// Fetches pending incoming friend requests and publishes them.
    pub async fn friend_requests(&self) -> Result<Vec<FriendRequest>, CoreError> {
        let epoch = self.account_epoch();
        let mark = self.forget_mark()?;
        let previous = self.friend_requests.latest();
        let session = self.active_session().await?;
        let rows = self
            .api
            .query::<Vec<RequestRow>>(&session.cookie, "friends.incomingRequests", None)
            .await;
        let requests: Vec<FriendRequest> = self
            .authorized(&session, rows)
            .await?
            .into_iter()
            .map(|row| FriendRequest {
                request_id: row.request_id,
                from_user_id: row.from_user.id,
                from_name: row.from_user.name,
            })
            .collect();
        self.update_lists(epoch, "friend request refresh", || {
            // A request accepted or declined during this fetch stays gone.
            if let Some(current) = self.friend_requests.latest()
                && previous.as_ref() != Some(&current)
            {
                return Ok(current);
            }
            let forgets = self.forgotten_since(mark)?;
            let requests: Vec<FriendRequest> = requests
                .into_iter()
                .filter(|request| !forgets.hides_sender(&request.from_user_id))
                .collect();
            self.friend_requests.publish(requests.clone());
            self.publish_counts();
            Ok(requests)
        })
        .await
    }

    /// Delivers the last friend requests immediately (if any), then every change.
    pub fn subscribe_friend_requests(
        &self,
        listener: Box<dyn FriendRequestsListener>,
    ) -> Arc<Subscription> {
        self.friend_requests.subscribe(Arc::from(listener))
    }

    /// Sends a friend request. Succeeds without a new request when you are
    /// already friends or a request is already pending. `Server(403)` when the
    /// account is unavailable (blocked, suspended, or policy not accepted).
    pub async fn send_friend_request(&self, user_id: String) -> Result<(), CoreError> {
        require_id("user_id", &user_id)?;
        self.friends_mutation("friends.sendRequest", json!({"toUserId": user_id}))
            .await
            .map(drop)
    }

    /// Accepts a request and removes it from the requests snapshot. Call
    /// `friends()` afterwards to load the new friend. `Server(403)` when the
    /// request is no longer available.
    pub async fn accept_friend_request(&self, request_id: String) -> Result<(), CoreError> {
        require_id("request_id", &request_id)?;
        let epoch = self.account_epoch();
        self.friends_mutation("friends.acceptRequest", json!({"requestId": request_id}))
            .await?;
        self.forget_request(epoch, &request_id).await
    }

    /// Declines (deletes) a request and removes it from the requests snapshot.
    /// `NotFound` when it is no longer pending.
    pub async fn decline_friend_request(&self, request_id: String) -> Result<(), CoreError> {
        require_id("request_id", &request_id)?;
        let epoch = self.account_epoch();
        let result = self
            .friends_mutation("friends.declineRequest", json!({"requestId": request_id}))
            .await?;
        // Gone either way: drop it from the snapshot before reporting.
        self.forget_request(epoch, &request_id).await?;
        if result.ok {
            Ok(())
        } else {
            Err(CoreError::NotFound {
                what: "This friend request".into(),
            })
        }
    }

    /// Removes the friendship (both directions) and drops the friend from the
    /// friends snapshot. Queued whisps to them stay in the outbox.
    pub async fn remove_friend(&self, friend_id: String) -> Result<(), CoreError> {
        require_id("friend_id", &friend_id)?;
        let epoch = self.account_epoch();
        let result = self
            .friends_mutation("friends.removeFriend", json!({"friendId": friend_id}))
            .await?;
        if !result.ok {
            return Err(CoreError::input(
                "friend_id",
                "must not be your own user ID",
            ));
        }
        self.update_lists(epoch, "friend removal", || self.forget_friend(&friend_id))
            .await
    }
}

impl WhispCore {
    pub(crate) async fn friends_impl(&self) -> Result<Vec<Friend>, CoreError> {
        let epoch = self.account_epoch();
        let mark = self.forget_mark()?;
        let session = self.active_session().await?;
        let device = self.device_input(&session).await;
        let rows = self
            .api
            .query::<Vec<FriendResponse>>(
                &session.cookie,
                "friends.list",
                self.friend_input(device.clone()),
            )
            .await;
        let rows = self
            .resolve_friend_rows(&session, rows, device.as_ref(), epoch, mark)
            .await?;
        self.update_lists(epoch, "friends refresh", || {
            let forgets = self.forgotten_since(mark)?;
            self.store_friend_rows(
                rows.into_iter()
                    .filter(|row| !forgets.hides_friend(&row.id))
                    .collect(),
            )?;
            Ok(self.publish_views())
        })
        .await
    }

    // Include the initial copies in the cold Friends response. Subsequent
    // refreshes need only references plus any new deliveries.
    pub(crate) fn friend_input(&self, mut input: Option<Value>) -> Option<Value> {
        if let Some(device) = &mut input
            && self.history_cache.lock().is_ok_and(|c| c.has_markers())
        {
            device["referencesOnly"] = json!(true);
        }
        input
    }

    /// The rows with every icon already verified in this process, and the
    /// markers still to resolve. Never waits, so an inbox refresh can publish.
    pub(crate) fn known_friend_rows(
        &self,
        responses: Vec<FriendResponse>,
        device: Option<&Value>,
    ) -> Result<(Vec<FriendRow>, PendingMarkers), CoreError> {
        let device = device.and_then(|input| input["deviceId"].as_str());
        let shown = self.friend_rows.lock().map_err(|_| poisoned())?.clone();
        let shown: std::collections::HashMap<&str, &FriendRow> = shown
            .iter()
            .flatten()
            .map(|row| (row.id.as_str(), row))
            .collect();
        let cache = self.history_cache.lock().map_err(|_| poisoned())?;
        let mut pending = PendingMarkers::default();
        let rows = responses
            .into_iter()
            .map(
                |FriendResponse {
                     mut row,
                     last_receipt,
                 }| {
                    if let (Some(marker), Some(device)) = (last_receipt, device) {
                        row.receipt_kind = marker.known(&cache, device, &row.id);
                        if row.receipt_kind.is_none() {
                            // The bounded cache may have dropped an icon on screen.
                            row.receipt_kind = shown
                                .get(row.id.as_str())
                                .filter(|old| {
                                    old.last_message_id.is_some()
                                        && old.last_message_id == row.last_message_id
                                })
                                .and_then(|old| old.receipt_kind);
                            pending.0.push((row.clone(), marker));
                        }
                    }
                    row
                },
            )
            .collect();
        Ok((rows, pending))
    }

    /// Resolves `pending` and fills the kinds into rows still shown as they
    /// were listed. A row a newer refresh changed keeps what that one found.
    pub(crate) async fn publish_markers(
        &self,
        session: &crate::session::ActiveSession,
        epoch: u64,
        mark: usize,
        device: Option<&Value>,
        PendingMarkers(pending): PendingMarkers,
    ) -> Result<(), CoreError> {
        let (listed, markers): (Vec<_>, Vec<_>) = pending
            .into_iter()
            .map(|(row, marker)| {
                let marker = Some((row.id.clone(), marker));
                (row, marker)
            })
            .unzip();
        let kinds = self
            .resolve_markers(session, markers, device, epoch, mark)
            .await?;
        if kinds.is_empty() {
            return Ok(());
        }
        let kinds: std::collections::HashMap<&str, (&FriendRow, MediaKind)> = kinds
            .into_iter()
            .map(|(index, kind)| (listed[index].id.as_str(), (&listed[index], kind)))
            .collect();
        self.update_lists(epoch, "friend icons", || {
            if let Some(rows) = self.friend_rows.lock().map_err(|_| poisoned())?.as_mut() {
                for row in rows {
                    if let Some((listed, kind)) = kinds.get(row.id.as_str())
                        && **listed == *row
                    {
                        row.receipt_kind = Some(*kind);
                    }
                }
            }
            self.publish_views();
            Ok(())
        })
        .await
    }

    /// Resolves every icon before the Friends screen publishes its rows.
    pub(crate) async fn resolve_friend_rows(
        &self,
        session: &crate::session::ActiveSession,
        response: Result<Vec<FriendResponse>, CoreError>,
        device: Option<&Value>,
        epoch: u64,
        mark: usize,
    ) -> Result<Vec<FriendRow>, CoreError> {
        let mut rows = self.authorized(session, response).await?;
        let markers = rows
            .iter_mut()
            .map(|response| {
                response
                    .last_receipt
                    .take()
                    .map(|marker| (response.row.id.clone(), marker))
            })
            .collect();
        for (index, kind) in self
            .resolve_markers(session, markers, device, epoch, mark)
            .await?
        {
            rows[index].row.receipt_kind = Some(kind);
        }
        Ok(rows.into_iter().map(|response| response.row).collect())
    }

    async fn friends_mutation(&self, path: &str, input: Value) -> Result<OkResponse, CoreError> {
        let session = self.active_session().await?;
        let result = self
            .api
            .mutate::<OkResponse>(&session.cookie, path, input)
            .await;
        self.authorized(&session, result).await
    }

    async fn forget_request(&self, epoch: u64, request_id: &str) -> Result<(), CoreError> {
        self.update_lists(epoch, "friend request update", || {
            if let Some(requests) = self.friend_requests.latest() {
                self.friend_requests.publish(
                    requests
                        .into_iter()
                        .filter(|request| request.request_id != request_id)
                        .collect(),
                );
                self.publish_counts();
            }
            Ok(())
        })
        .await
    }

    /// Drops one friend from the cached rows and republishes.
    pub(crate) fn forget_friend_rows(&self, friend_id: &str) -> Result<(), CoreError> {
        self.history_cache
            .lock()
            .map_err(|_| poisoned())?
            .forget(friend_id);
        if let Some(rows) = self.friend_rows.lock().map_err(|_| poisoned())?.as_mut() {
            rows.retain(|row| row.id != friend_id);
        }
        self.publish_views();
        Ok(())
    }

    pub(crate) fn store_friend_rows(&self, rows: Vec<FriendRow>) -> Result<(), CoreError> {
        self.history_cache
            .lock()
            .map_err(|_| poisoned())?
            .retain_friends(&rows.iter().map(|row| row.id.as_str()).collect());
        *self.friend_rows.lock().map_err(|_| poisoned())? = Some(rows);
        Ok(())
    }
}

/// IDs are opaque server strings; reject only what the server rejects (empty).
pub(crate) fn require_id(field: &str, value: &str) -> Result<(), CoreError> {
    if value.is_empty() || value.len() > 128 {
        return Err(CoreError::input(
            field,
            "must be an ID returned by whisp-core",
        ));
    }
    Ok(())
}

pub(crate) fn poisoned() -> CoreError {
    CoreError::storage("friends state", "the in-memory friends state is poisoned")
}

#[cfg(test)]
#[path = "friends_tests.rs"]
mod tests;
