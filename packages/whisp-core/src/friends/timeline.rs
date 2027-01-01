//! Metadata first. Resolve only device-authorized media hints missing from memory.
use super::poisoned;
use crate::{CoreError, MediaKind, WhispCore};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use std::{collections::HashMap, time::SystemTime};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, uniffi::Enum)]
#[serde(rename_all = "lowercase")]
pub enum HistoryFilter {
    All,
    Sent,
    Received,
}

/// Direct deliveries, newest first. History never contains media or download URLs.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FriendHistoryPage {
    pub sent: u32,
    pub received: u32,
    pub entries: Vec<FriendHistoryEntry>,
    pub next_cursor: Option<String>,
    #[uniffi(default)]
    pub observed_at: Option<SystemTime>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FriendHistoryEntry {
    pub id: String,
    pub sent_by_me: bool,
    pub sent_at: SystemTime,
    pub opened_at: Option<SystemTime>,
    #[uniffi(default)]
    pub replayed_at: Option<SystemTime>,
    /// None for older deliveries and when this device has no verified copy.
    #[uniffi(default)]
    pub media_kind: Option<MediaKind>,
    #[uniffi(default = false)]
    pub marker_pending: bool,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct HistoryPage {
    sent: u32,
    received: u32,
    entries: Vec<HistoryRow>,
    next_cursor: Option<String>,
    observed_at: Option<i64>,
    #[serde(default)]
    changes: Vec<OpenChange>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct OpenChange {
    id: String,
    opened_at: i64,
    #[serde(default)]
    replayed_at: Option<i64>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct Marker {
    id: String,
    sent_by_me: bool,
    envelope: Option<whisp_mls::history::Envelope>,
}

impl Marker {
    /// The kind verified earlier in this process for this same receipt.
    pub(super) fn known(
        &self,
        cache: &crate::history_cache::HistoryCache,
        device: &str,
        friend: &str,
    ) -> Option<MediaKind> {
        cache.kind(device, friend, &self.id, self.sent_by_me)
    }

    fn kind(
        &self,
        reader: &whisp_mls::history::Reader,
        root: &str,
        device: &crate::device::Device,
        friend: &str,
    ) -> Option<MediaKind> {
        let (sender, recipient) = if self.sent_by_me {
            (device.user_id.as_str(), friend)
        } else {
            (friend, device.user_id.as_str())
        };
        let receipt = whisp_mls::history::Receipt {
            delivery: &self.id,
            sender,
            recipient,
        };
        let kind = reader
            .open(root, &device.device_id, &receipt, self.envelope.as_ref()?)
            .ok()?;
        Some(if kind.video() {
            MediaKind::Video
        } else {
            MediaKind::Photo
        })
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct HistoryRow {
    #[serde(flatten)]
    marker: Marker,
    #[serde(default)]
    has_marker: bool,
    sent_at: i64,
    opened_at: Option<i64>,
    #[serde(default)]
    replayed_at: Option<i64>,
}

#[whisp_core_macros::export]
impl WhispCore {
    /// Synchronous first paint, with no filesystem or network I/O.
    pub fn cached_friend_history(&self, friend_id: String) -> Option<FriendHistoryPage> {
        self.history_cache.lock().ok()?.get(&friend_id)
    }

    pub async fn friend_history(
        &self,
        friend_id: String,
        filter: HistoryFilter,
        cursor: Option<String>,
    ) -> Result<FriendHistoryPage, CoreError> {
        self.history_metadata(friend_id, filter, cursor, None).await
    }

    /// Refresh the newest receipts and any older rows opened while on screen.
    pub async fn refresh_friend_history(
        &self,
        friend_id: String,
        filter: HistoryFilter,
        previous: FriendHistoryPage,
    ) -> Result<FriendHistoryPage, CoreError> {
        self.history_metadata(friend_id, filter, None, Some(previous))
            .await
    }

    /// Resolve icons separately so the timeline never waits for the device lease.
    pub async fn history_media(
        &self,
        friend_id: String,
        mut page: FriendHistoryPage,
    ) -> Result<FriendHistoryPage, CoreError> {
        let epoch = self.account_epoch();
        let mark = self.forget_mark()?;
        let session = self.active_session().await?;
        let markers = page
            .entries
            .iter()
            .map(|entry| {
                entry.marker_pending.then(|| {
                    (
                        friend_id.clone(),
                        Marker {
                            id: entry.id.clone(),
                            sent_by_me: entry.sent_by_me,
                            envelope: None,
                        },
                    )
                })
            })
            .collect();
        let device = self.device_input(&session).await;
        let kinds = self
            .resolve_markers(&session, markers, device.as_ref(), epoch, mark)
            .await?;
        self.in_account(epoch, "History markers", || {
            self.check_friend(mark, &friend_id)?;
            for (index, kind) in kinds {
                page.entries[index].media_kind = Some(kind);
                page.entries[index].marker_pending = false;
            }
            Ok(page)
        })
    }
}
impl WhispCore {
    fn check_friend(&self, mark: usize, friend: &str) -> Result<(), CoreError> {
        if self.forgotten_since(mark)?.hides_friend(friend) {
            return Err(CoreError::NotFound {
                what: "History for this friendship".into(),
            });
        }
        Ok(())
    }

    async fn history_metadata(
        &self,
        friend_id: String,
        filter: HistoryFilter,
        cursor: Option<String>,
        previous: Option<FriendHistoryPage>,
    ) -> Result<FriendHistoryPage, CoreError> {
        let epoch = self.account_epoch();
        let mark = self.forget_mark()?;
        let session = self.active_session().await?;
        let mut input = self
            .device_input(&session)
            .await
            .unwrap_or_else(|| json!({}));
        let device = input["deviceId"].as_str().map(str::to_owned);
        input["referencesOnly"] = json!(true);
        input["friendId"] = json!(friend_id);
        input["filter"] = json!(filter);
        input["cursor"] = json!(cursor);
        // Only the server knows whether new arrivals displaced a loaded row.
        if let Some(last) = previous
            .as_ref()
            .and_then(|p| p.observed_at)
            .and_then(|at| at.duration_since(SystemTime::UNIX_EPOCH).ok())
        {
            input["openedSince"] = json!(last.as_millis());
        }
        let response = self
            .api
            .query::<HistoryPage>(&session.cookie, "friends.history", Some(input))
            .await;
        let page = match self.authorized(&session, response).await {
            Ok(page) => page,
            Err(CoreError::Server {
                status: 403 | 404, ..
            }) => {
                return self.in_account(epoch, "friend history", || {
                    self.history_cache
                        .lock()
                        .map_err(|_| poisoned())?
                        .forget(&friend_id);
                    Err(CoreError::NotFound {
                        what: "History for this friendship".into(),
                    })
                });
            }
            Err(error) => return Err(error),
        };
        let (mut entries, markers): (Vec<_>, Vec<_>) = page
            .entries
            .into_iter()
            .map(|row| {
                let entry = FriendHistoryEntry {
                    id: row.marker.id.clone(),
                    media_kind: None,
                    marker_pending: row.has_marker,
                    sent_by_me: row.marker.sent_by_me,
                    sent_at: crate::timestamp::system_time(row.sent_at),
                    opened_at: row.opened_at.map(crate::timestamp::system_time),
                    replayed_at: row.replayed_at.map(crate::timestamp::system_time),
                };
                let legacy = row
                    .marker
                    .envelope
                    .is_some()
                    .then(|| (friend_id.clone(), row.marker));
                (entry, legacy)
            })
            .unzip();
        // A preview running the earlier endpoint returns embedded copies.
        for (index, kind) in self.verified_markers(&session, markers).await {
            entries[index].media_kind = Some(kind);
        }
        self.in_account(epoch, "friend history", || {
            self.check_friend(mark, &friend_id)?;
            let mut cache = self.history_cache.lock().map_err(|_| poisoned())?;
            if let Some(device) = device {
                for entry in entries.iter_mut().filter(|entry| entry.marker_pending) {
                    entry.media_kind = cache.kind(&device, &friend_id, &entry.id, entry.sent_by_me);
                    entry.marker_pending = entry.media_kind.is_none();
                }
            }
            let head = FriendHistoryPage {
                sent: page.sent,
                received: page.received,
                entries,
                next_cursor: page.next_cursor,
                observed_at: page.observed_at.map(crate::timestamp::system_time),
            };
            if filter == HistoryFilter::All && cursor.is_none() {
                cache.put(friend_id, head.clone());
            }
            drop(cache);
            Ok(if let Some(previous) = previous {
                head.refresh(
                    previous,
                    page.changes
                        .into_iter()
                        .map(|change| {
                            (
                                change.id,
                                (
                                    crate::timestamp::system_time(change.opened_at),
                                    change.replayed_at.map(crate::timestamp::system_time),
                                ),
                            )
                        })
                        .collect(),
                )
            } else {
                head
            })
        })
    }

    /// Older servers provide inline envelopes. With compact responses, join
    /// authorized references against the local cache before batching misses.
    pub(super) async fn resolve_markers(
        &self,
        session: &crate::session::ActiveSession,
        mut markers: Vec<Option<(String, Marker)>>,
        input: Option<&Value>,
        epoch: u64,
        mark: usize,
    ) -> Result<Vec<(usize, MediaKind)>, CoreError> {
        let Some(device) = input.and_then(|input| input["deviceId"].as_str()) else {
            return Ok(vec![]);
        };
        let mut hits = Vec::new();
        let mut misses = Vec::new();
        {
            let cache = self.history_cache.lock().map_err(|_| poisoned())?;
            for (index, slot) in markers.iter_mut().enumerate() {
                let Some((friend, marker)) = slot else {
                    continue;
                };
                if marker.envelope.is_none()
                    && let Some(kind) = cache.kind(device, friend, &marker.id, marker.sent_by_me)
                {
                    hits.push((index, kind));
                    *slot = None;
                } else if marker.envelope.is_none() && uuid::Uuid::parse_str(&marker.id).is_ok() {
                    misses.push(marker.id.clone());
                }
            }
        }
        if markers.iter().all(Option::is_none) {
            return Ok(hits);
        }
        for ids in misses.chunks(50) {
            let result = self
                .api
                .query::<Vec<Marker>>(
                    &session.cookie,
                    "friends.receiptMarkers",
                    Some(json!({"deviceId":device,"deliveries":ids})),
                )
                .await;
            let copies = match self.authorized(session, result).await {
                Ok(copies) => copies,
                Err(err @ (CoreError::Unauthorized | CoreError::AccountChanged { .. })) => {
                    return Err(err);
                }
                // Optional icons must never prevent inbox refresh.
                Err(_) => {
                    self.lists_updated();
                    break;
                }
            };
            let mut envelopes: HashMap<_, _> = copies
                .into_iter()
                .map(|m| ((m.id, m.sent_by_me), m.envelope))
                .collect();
            for (_, marker) in markers
                .iter_mut()
                .flatten()
                .filter(|(_, m)| m.envelope.is_none())
            {
                marker.envelope = envelopes
                    .remove(&(marker.id.clone(), marker.sent_by_me))
                    .flatten();
            }
        }
        let keys: Vec<_> = markers
            .iter()
            .map(|slot| {
                slot.as_ref()
                    .map(|(f, m)| (f.clone(), m.id.clone(), m.sent_by_me))
            })
            .collect();
        let fresh = self.verified_markers(session, markers).await;
        self.in_account(epoch, "receipt markers", || {
            let forgets = self.forgotten_since(mark)?;
            let mut cache = self.history_cache.lock().map_err(|_| poisoned())?;
            for (index, kind) in &fresh {
                if let Some((friend, id, outgoing)) = &keys[*index]
                    && !forgets.hides_friend(friend)
                {
                    cache.remember(device, friend, id, *outgoing, *kind);
                }
            }
            hits.extend(fresh);
            Ok(hits)
        })
    }

    /// Display-only. A locked key store or damaged marker must never prevent
    /// delivery, list refresh or viewing times. Keep indices local to this batch.
    async fn verified_markers(
        &self,
        session: &crate::session::ActiveSession,
        markers: Vec<Option<(String, Marker)>>,
    ) -> Vec<(usize, MediaKind)> {
        if !markers.iter().flatten().any(|(_, m)| m.envelope.is_some()) {
            return Vec::new();
        }
        let Ok(device) = self
            .device(session, crate::device::DeviceAccess::Existing)
            .await
        else {
            self.lists_updated();
            return Vec::new();
        };
        device
            .read_history(move |reader, root, device| {
                markers
                    .into_iter()
                    .enumerate()
                    .filter_map(|(index, pair)| {
                        let (friend, marker) = pair?;
                        Some((index, marker.kind(reader, root, device, &friend)?))
                    })
                    .collect()
            })
            .await
            .unwrap_or_else(|_| {
                self.lists_updated();
                Vec::new()
            })
    }
}
