//! Received whisps: inbox listing, opening (decrypt to a private file), and
//! view acknowledgment, with the checks of the removed Expo app
//! (`apps/expo/src/utils/mls-media.ts` in git history): opening always reauthorizes the delivery with the server, checks message,
//! sender and group IDs against the authenticated descriptor, and marks the
//! delivery read only when native acknowledges a successful display.
use crate::{
    CoreError, MediaKind, WhispCore,
    client::blocking,
    device::{self, Device, DeviceAccess},
    friends::FriendRow,
    session::ActiveSession,
};
use serde::Deserialize;
use serde_json::{Value, json};
use std::{
    collections::{BTreeMap, HashMap, HashSet},
    fs,
    path::PathBuf,
    sync::Arc,
    time::SystemTime,
};

/// `Message.mimeType` of MLS-encrypted whisps.
const ENCRYPTED_MIME: &str = "application/vnd.whisp.mls.v1";

/// One unread delivery addressed to this account.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct InboxItem {
    /// Pass to `open_whisp`, `acknowledge_viewed`, `release_whisp`.
    pub delivery_id: String,
    pub message_id: String,
    pub sender_id: String,
    /// Sender display name when the sender is a known friend.
    pub sender_name: Option<String>,
    pub received_at: SystemTime,
    /// Known once the authenticated descriptor is available locally; `None`
    /// means the type is not verified yet (render a generic tile).
    pub media_kind: Option<MediaKind>,
    /// Set for group whisps (`group_inbox`); `None` in the direct inbox.
    #[uniffi(default)]
    pub group_id: Option<String>,
}

/// A decrypted whisp ready for display.
///
/// `plaintext_path` is a private temporary file owned by Rust. Display it, call
/// `acknowledge_viewed` after the image rendered or the video became ready, then
/// call `release_whisp` when the viewer closes or the app backgrounds.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct OpenedWhisp {
    pub delivery_id: String,
    pub message_id: String,
    pub sender_id: String,
    pub media_kind: MediaKind,
    /// Absolute path inside `CoreConfig::cache_dir`. `.jpg` for photos, `.mp4` for videos.
    pub plaintext_path: String,
    /// Video length from the MP4 header, for the viewer's progress ring.
    /// `None` for photos or when the header is unreadable.
    #[uniffi(default)]
    pub duration_ms: Option<u64>,
    /// Set for group whisps.
    #[uniffi(default)]
    pub group_id: Option<String>,
}

/// A `messages.inbox` row (superjson `createdAt` decoded to Unix ms).
#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct Delivery {
    pub delivery_id: String,
    message_id: String,
    pub sender_id: String,
    pub group_id: Option<String>,
    file_url: String,
    mime_type: Option<String>,
    pub created_at: i64,
    /// Direct MLS session locator, present for encrypted direct whisps.
    conversation_id: Option<String>,
}

impl Delivery {
    /// The list item; `verified` is the authenticated media kind of an
    /// encrypted whisp, if known.
    pub(crate) fn item(
        &self,
        sender_name: Option<String>,
        verified: Option<MediaKind>,
    ) -> InboxItem {
        InboxItem {
            delivery_id: self.delivery_id.clone(),
            message_id: self.message_id.clone(),
            sender_id: self.sender_id.clone(),
            sender_name,
            received_at: crate::timestamp::system_time(self.created_at),
            media_kind: match self.mime_type.as_deref() {
                Some(ENCRYPTED_MIME) => verified,
                other => media_kind(other),
            },
            group_id: self.group_id.clone(),
        }
    }
}

/// `mls.delivery`: fresh authorization for this device to open a delivery.
#[derive(Deserialize)]
#[serde(tag = "kind", rename_all = "camelCase")]
enum Authorization {
    Legacy,
    #[serde(rename_all = "camelCase")]
    Mls {
        message_id: String,
        conversation_id: String,
        group_id: Option<String>,
    },
}

/// The authenticated MLS media descriptor (`whisp_mls` conversation records).
#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Descriptor {
    message_id: String,
    sender_id: String,
    group_id: Option<String>,
    key: String,
    mime_type: String,
}

/// A whisp handed to a viewer. `purge_plaintext` never deletes `plaintext`.
#[derive(Clone)]
pub(crate) struct OpenedRecord {
    pub plaintext: PathBuf,
    target: ViewTarget,
}

/// What acknowledging an opened whisp needs. `release_whisp` keeps it (in
/// `WhispCore::released`) when the whisp was not acknowledged yet, so an
/// acknowledgment arriving after release still marks it read.
#[derive(Clone)]
pub(crate) struct ViewTarget {
    whisp: OpenedWhisp,
    device: Device,
    /// `Some` for MLS whisps: the descriptor to retire after acknowledgment.
    conversation_id: Option<String>,
    /// Locked while the view receipt is recorded, so `release_whisp` waits
    /// for an acknowledgment in progress before deciding on cleanup.
    view: Arc<tokio::sync::Mutex<ViewState>>,
}

/// Deliveries acknowledged in this account epoch, so a listing fetched before
/// an acknowledgment never republishes it. Each entry is retired by the first
/// full listing fetched after it that no longer lists the delivery, so the set
/// holds only acknowledgments the server may still report.
#[derive(Default)]
pub(crate) struct Acknowledged {
    /// Sequence number of the next acknowledgment.
    next: u64,
    ids: HashMap<String, u64>,
    /// Every delivery viewed in this epoch, never retired, so an open that
    /// was already in flight cannot show it again.
    viewed: HashSet<String>,
}

impl Acknowledged {
    /// Capture before a listing's request; pass to `retire_unlisted`.
    pub(crate) fn mark(&self) -> u64 {
        self.next
    }

    /// Record once the view receipt is on disk (`receipts.rs`).
    pub(crate) fn insert(&mut self, delivery_id: String) {
        self.viewed.insert(delivery_id.clone());
        self.ids.insert(delivery_id, self.next);
        self.next += 1;
    }

    pub(crate) fn contains(&self, delivery_id: &str) -> bool {
        self.ids.contains_key(delivery_id)
    }

    /// Whether `delivery_id` was viewed in this epoch, even if since retired.
    pub(crate) fn viewed(&self, delivery_id: &str) -> bool {
        self.viewed.contains(delivery_id)
    }

    /// Retires acknowledgments confirmed before `mark` that a complete
    /// listing fetched after `mark` no longer `listed`.
    pub(crate) fn retire_unlisted(&mut self, mark: u64, listed: impl Fn(&str) -> bool) {
        self.ids
            .retain(|delivery_id, sequence| *sequence >= mark || listed(delivery_id));
    }

    pub(crate) fn clear(&mut self) {
        self.ids.clear();
        self.viewed.clear();
    }

    #[cfg(test)]
    pub(crate) fn is_empty(&self) -> bool {
        self.ids.is_empty()
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum ViewState {
    Unacknowledged,
    /// The view receipt is recorded.
    Acknowledged,
}

/// Which unverified media kinds a refresh syncs conversations for.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum KindSync {
    /// Every one, retrying whisps an earlier refresh could not verify.
    All,
    /// Only whisps no earlier refresh tried (foreground polls), so a whisp
    /// this device holds no key for is not synced every poll.
    Untried,
}

impl WhispCore {
    pub(crate) async fn refresh_inbox_impl(&self) -> Result<Vec<InboxItem>, CoreError> {
        self.refresh_inbox_syncing(KindSync::All).await
    }

    pub(crate) async fn refresh_inbox_syncing(
        &self,
        sync: KindSync,
    ) -> Result<Vec<InboxItem>, CoreError> {
        let epoch = self.account_epoch();
        let mark = self.forget_mark()?;
        let acknowledged_mark = self.acknowledged.lock().map_err(|_| poisoned())?.mark();
        let session = self.active_session().await?;
        // Acknowledgments not confirmed yet (failed, or the app was killed)
        // are sent first; whatever is still pending stays hidden.
        let pending = self.deliver_receipts(&session).await?;
        self.remember_receipts(epoch, pending)?;
        let device = self.device_input(&session).await;
        let (deliveries, friends) = tokio::join!(
            self.api
                .query::<Vec<Delivery>>(&session.cookie, "messages.inbox", device.clone()),
            self.api
                .query::<Vec<FriendRow>>(&session.cookie, "friends.list", device),
        );
        let mut deliveries = self.authorized(&session, deliveries).await?;
        let friend_rows = self.authorized(&session, friends).await?;
        let names: HashMap<String, String> = friend_rows
            .iter()
            .map(|row| (row.id.clone(), row.name.clone()))
            .collect();
        deliveries.sort_by_key(|d| std::cmp::Reverse(d.created_at));
        // The direct inbox lists direct whisps; group whisps are cached for
        // `open_whisp` and listed per group by `group_inbox`.
        let direct: Vec<&Delivery> = deliveries.iter().filter(|d| d.group_id.is_none()).collect();
        let kinds = self.verified_kinds(&session, &direct, sync).await;
        let items: Vec<InboxItem> = direct
            .iter()
            .map(|d| {
                d.item(
                    names.get(&d.sender_id).cloned(),
                    kinds.get(&d.message_id).copied(),
                )
            })
            .collect();
        self.in_account(epoch, "inbox refresh", || {
            let forgets = self.forgotten_since(mark)?;
            // Held until published: an acknowledgment cannot slip in between.
            let mut acknowledged = self.acknowledged.lock().map_err(|_| poisoned())?;
            // `messages.inbox` lists every unread delivery, direct and group.
            let listed: HashSet<&str> = deliveries.iter().map(|d| d.delivery_id.as_str()).collect();
            acknowledged.retire_unlisted(acknowledged_mark, |id| listed.contains(id));
            drop(listed);
            let items: Vec<InboxItem> = items
                .into_iter()
                .filter(|item| {
                    !acknowledged.contains(&item.delivery_id)
                        && !forgets.hides_sender(&item.sender_id)
                })
                .collect();
            let deliveries: Vec<Delivery> = deliveries
                .into_iter()
                .filter(|d| {
                    !acknowledged.contains(&d.delivery_id) && !forgets.hides_sender(&d.sender_id)
                })
                .collect();
            self.publish_group_inboxes(&deliveries, &names)?;
            *self.deliveries.lock().map_err(|_| poisoned())? = deliveries
                .into_iter()
                .map(|d| (d.delivery_id.clone(), d))
                .collect();
            self.inbox.publish(items.clone());
            drop(acknowledged);
            self.store_friend_rows(
                friend_rows
                    .into_iter()
                    .filter(|row| !forgets.hides_friend(&row.id))
                    .collect(),
            )?;
            self.publish_views();
            Ok(items)
        })
    }

    /// Media kinds from authenticated local descriptors, syncing each direct
    /// conversation at most once (`readWhispMediaKind`) for whisps `sync`
    /// allows. Display metadata only: any failure leaves the kind unverified
    /// (`None`) rather than failing the inbox, and opening always reauthorizes.
    async fn verified_kinds(
        &self,
        session: &ActiveSession,
        deliveries: &[&Delivery],
        sync: KindSync,
    ) -> HashMap<String, MediaKind> {
        let mut wanted: BTreeMap<&str, Vec<&Delivery>> = BTreeMap::new();
        for delivery in deliveries {
            if delivery.mime_type.as_deref() == Some(ENCRYPTED_MIME)
                && let Some(conversation) = &delivery.conversation_id
            {
                wanted.entry(conversation).or_default().push(delivery);
            }
        }
        let mut kinds = HashMap::new();
        if wanted.is_empty() {
            return kinds;
        }
        let tried = match sync {
            KindSync::All => HashSet::new(),
            KindSync::Untried => self
                .unverified
                .lock()
                .map(|u| u.clone())
                .unwrap_or_default(),
        };
        let Ok(device) = self.device(session, DeviceAccess::Existing).await else {
            return kinds;
        };
        let Ok(lease) = device::lease(&device.root).await else {
            return kinds;
        };
        let config = self.mls_config(session, &device);
        for (conversation, messages) in &wanted {
            // `Some` once this conversation synced, successfully or not.
            let mut synced: Option<Option<BTreeMap<String, Value>>> = None;
            for delivery in messages {
                let mut descriptor = whisp_mls::read_native_descriptor(
                    config.clone(),
                    (*conversation).into(),
                    delivery.message_id.clone(),
                )
                .await
                .ok()
                .flatten()
                .and_then(|text| serde_json::from_str::<Descriptor>(&text).ok());
                if descriptor.is_none() && !tried.contains(&delivery.message_id) {
                    if synced.is_none() {
                        synced = Some(
                            whisp_mls::sync_native_conversation(
                                config.clone(),
                                (*conversation).into(),
                            )
                            .await
                            .ok()
                            .and_then(|text| serde_json::from_str::<Option<_>>(&text).ok())
                            .flatten(),
                        );
                    }
                    descriptor = synced
                        .as_ref()
                        .and_then(|all| all.as_ref())
                        .and_then(|all| all.get(&delivery.message_id))
                        .and_then(|value| serde_json::from_value(value.clone()).ok());
                }
                if let Some(descriptor) = descriptor
                    && descriptor.message_id == delivery.message_id
                    && descriptor.sender_id == delivery.sender_id
                    && descriptor.group_id.is_none()
                    && let Some(kind) = media_kind(Some(&descriptor.mime_type))
                {
                    kinds.insert(delivery.message_id.clone(), kind);
                }
            }
        }
        drop(lease);
        if let Ok(mut unverified) = self.unverified.lock() {
            *unverified = wanted
                .values()
                .flatten()
                .map(|delivery| &delivery.message_id)
                .filter(|id| !kinds.contains_key(*id))
                .cloned()
                .collect();
        }
        kinds
    }

    pub(crate) async fn open_whisp_impl(
        &self,
        delivery_id: String,
    ) -> Result<OpenedWhisp, CoreError> {
        let epoch = self.account_epoch();
        let session = self.active_session().await?;
        let stale = {
            let mut opened = self.opened.lock().map_err(|_| poisoned())?;
            match opened.get(&delivery_id) {
                Some(open) if open.target.device.user_id == session.account.id => {
                    return Ok(open.target.whisp.clone());
                }
                // Opened under another account: never hand out its plaintext.
                Some(_) => opened.remove(&delivery_id),
                None => None,
            }
        };
        if let Some(stale) = stale {
            remove_plaintext(&stale.plaintext).await?;
        }
        // Shown before: consumed here even while the server has not
        // confirmed it read yet.
        if self
            .receipt_pending(&session.account.id, &delivery_id)
            .await?
        {
            return Err(crate::receipts::already_viewed());
        }
        let delivery = match self.cached_delivery(&delivery_id)? {
            Some(delivery) => delivery,
            None => {
                self.refresh_inbox_impl().await?;
                self.cached_delivery(&delivery_id)?
                    .ok_or_else(|| CoreError::NotFound {
                        what: "This whisp".into(),
                    })?
            }
        };
        let device = self.device(&session, DeviceAccess::CreateIfMissing).await?;
        self.register_device(&session, &device).await?;
        // Authorization is required even when the descriptor is already local.
        let authorization = self
            .api
            .query::<Authorization>(
                &session.cookie,
                "mls.delivery",
                Some(json!({"deviceId": device.device_id, "deliveryId": delivery.delivery_id})),
            )
            .await;
        let authorization = self.authorized(&session, authorization).await?;
        let plaintext_dir = self.config.plaintext_dir();
        let directory = plaintext_dir.clone();
        blocking(move || {
            fs::create_dir_all(&directory)
                .map_err(|e| CoreError::storage("plaintext directory creation", e))
        })
        .await?;
        let (kind, conversation_id, plaintext) = match authorization {
            Authorization::Legacy => {
                if delivery.mime_type.as_deref() == Some(ENCRYPTED_MIME) {
                    return Err(mismatch(
                        "this encrypted whisp is missing its delivery keys. It has not been marked read",
                    ));
                }
                let kind = media_kind(delivery.mime_type.as_deref())
                    .ok_or_else(|| mismatch("this whisp's media type is not supported"))?;
                let plaintext = plaintext_dir.join(plaintext_name(kind));
                self.api.download(&delivery.file_url, &plaintext).await?;
                (kind, None, plaintext)
            }
            Authorization::Mls {
                message_id,
                conversation_id,
                group_id,
            } => {
                if message_id != delivery.message_id {
                    return Err(mismatch(
                        "the encrypted whisp does not match this delivery. It remains unread",
                    ));
                }
                let descriptor = self
                    .descriptor(&session, &device, &conversation_id, &message_id)
                    .await?
                    .ok_or_else(|| mismatch("this whisp has no valid media key on this device. Open it on an original recipient device, or ask the sender to resend it. It remains unread"))?;
                if descriptor.message_id != delivery.message_id
                    || descriptor.sender_id != delivery.sender_id
                    || descriptor.group_id != group_id
                    || descriptor.group_id != delivery.group_id
                {
                    return Err(mismatch(
                        "the encrypted whisp does not match this delivery. It remains unread",
                    ));
                }
                let kind = media_kind(Some(&descriptor.mime_type))
                    .ok_or_else(|| mismatch("this whisp's media type is not supported"))?;
                let plaintext = plaintext_dir.join(plaintext_name(kind));
                self.decrypt(&delivery.file_url, &descriptor.key, &plaintext)
                    .await?;
                (kind, Some(conversation_id), plaintext)
            }
        };
        // Display metadata only: a failed lookup never fails the open.
        let duration_ms = match kind {
            MediaKind::Video => {
                let path = plaintext.clone();
                blocking(move || Ok(crate::media::mp4_duration_ms(&path)))
                    .await
                    .ok()
                    .flatten()
            }
            MediaKind::Photo => None,
        };
        // Media work ran without the device lease: never display it after an
        // account switch or identity reset.
        if let Err(error) = self.ensure_device_current(&device, "opening a whisp").await {
            remove_plaintext(&plaintext).await?;
            return Err(error);
        }
        let whisp = OpenedWhisp {
            delivery_id: delivery.delivery_id.clone(),
            message_id: delivery.message_id,
            sender_id: delivery.sender_id,
            media_kind: kind,
            plaintext_path: plaintext.to_string_lossy().into_owned(),
            group_id: delivery.group_id,
            duration_ms,
        };
        let record = OpenedRecord {
            plaintext: plaintext.clone(),
            target: ViewTarget {
                whisp: whisp.clone(),
                device,
                conversation_id,
                view: Arc::new(tokio::sync::Mutex::new(ViewState::Unacknowledged)),
            },
        };
        let inserted = self.in_account(epoch, "opening a whisp", || {
            // Viewed while this open was in flight (acknowledgment records it
            // under the same epoch lock).
            if self
                .acknowledged
                .lock()
                .map_err(|_| poisoned())?
                .viewed(&delivery.delivery_id)
            {
                return Err(crate::receipts::already_viewed());
            }
            let mut opened = self.opened.lock().map_err(|_| poisoned())?;
            Ok(match opened.entry(delivery.delivery_id) {
                // A concurrent open of the same delivery won: keep one plaintext.
                std::collections::hash_map::Entry::Occupied(existing) => {
                    Some(existing.get().target.whisp.clone())
                }
                std::collections::hash_map::Entry::Vacant(slot) => {
                    // Opened again after an unseen release: this record replaces it.
                    self.released
                        .lock()
                        .map_err(|_| poisoned())?
                        .remove(slot.key());
                    slot.insert(record);
                    None
                }
            })
        });
        match inserted {
            Ok(None) => Ok(whisp),
            Ok(Some(existing)) => {
                remove_plaintext(&plaintext).await?;
                Ok(existing)
            }
            Err(error) => {
                remove_plaintext(&plaintext).await?;
                Err(error)
            }
        }
    }

    pub(crate) async fn acknowledge_viewed_impl(
        &self,
        delivery_id: String,
    ) -> Result<(), CoreError> {
        let epoch = self.account_epoch();
        let target = self
            .view_target(&delivery_id)?
            .ok_or_else(|| CoreError::NotFound {
                what: "This opened whisp".into(),
            })?;
        let first = {
            let mut view = target.view.lock().await;
            let first = *view == ViewState::Unacknowledged;
            if first {
                // On disk before anything else: from here the whisp is
                // consumed on this device whatever happens next.
                let receipt = crate::receipts::Receipt::new(
                    &delivery_id,
                    &target.whisp.message_id,
                    &target.device.device_id,
                    target.conversation_id.as_deref(),
                );
                if let Err(error) = self.record_receipt(&target.device.user_id, receipt).await {
                    // Shown all the same: never open it again in this
                    // process, and tell the server now, as the receipt would.
                    self.unrecorded_views
                        .lock()
                        .map_err(|_| poisoned())?
                        .insert(delivery_id.clone());
                    if let Ok(session) = self.active_session().await
                        && session.account.id == target.device.user_id
                    {
                        let marked = self
                            .api
                            .mutate::<Value>(
                                &session.cookie,
                                "messages.markRead",
                                json!({"deliveryId": delivery_id}),
                            )
                            .await;
                        // Best effort: the storage error below is what the
                        // caller reports; a failed mark only means another
                        // device could still open it.
                        let _ = self.authorized(&session, marked).await;
                    }
                    return Err(error);
                }
                *view = ViewState::Acknowledged;
            }
            first
        };
        self.released
            .lock()
            .map_err(|_| poisoned())?
            .remove(&delivery_id);
        if first {
            // Under the epoch lock, so the read-modify-write of the snapshots
            // cannot interleave with a refresh publishing or reach the next
            // account. After an account switch the receipt still stands;
            // only the local updates are skipped.
            let updated = self.in_account(epoch, "acknowledging a whisp", || {
                // A refresh already in flight filters it out when it publishes.
                let mut acknowledged = self.acknowledged.lock().map_err(|_| poisoned())?;
                acknowledged.insert(delivery_id.clone());
                self.deliveries
                    .lock()
                    .map_err(|_| poisoned())?
                    .remove(&delivery_id);
                if let Some(items) = self.inbox.latest() {
                    self.inbox.publish(
                        items
                            .into_iter()
                            .filter(|item| item.delivery_id != delivery_id)
                            .collect(),
                    );
                }
                if let Some(group) = &target.whisp.group_id {
                    self.decrement_group_unread(group);
                    self.update_group_inbox(group, |item| item.delivery_id != delivery_id)?;
                }
                drop(acknowledged);
                self.publish_views();
                Ok(())
            });
            match updated {
                Ok(()) | Err(CoreError::AccountChanged { .. }) => {}
                Err(error) => return Err(error),
            }
        }
        let session = self.active_session().await?;
        if session.account.id != target.device.user_id {
            // Delivered by a refresh once that account signs in again.
            return Err(CoreError::AccountChanged {
                operation: "acknowledging a whisp".into(),
            });
        }
        self.deliver_receipt(&session, &delivery_id).await
    }

    pub(crate) async fn confirm_unviewed_impl(&self, delivery_id: String) -> Result<(), CoreError> {
        let session = self.active_session().await?;
        let device_id = {
            let opened = self.opened.lock().map_err(|_| poisoned())?;
            match opened.get(&delivery_id) {
                Some(open) if open.target.device.user_id == session.account.id => {
                    open.target.device.device_id.clone()
                }
                _ => {
                    return Err(CoreError::input(
                        "confirming a whisp is unviewed",
                        "this whisp is not open on this account; open it first",
                    ));
                }
            }
        };
        let viewed = if self
            .receipt_pending(&session.account.id, &delivery_id)
            .await?
        {
            Err(crate::receipts::already_viewed())
        } else {
            let authorization = self
                .api
                .query::<Authorization>(
                    &session.cookie,
                    "mls.delivery",
                    Some(json!({"deviceId": device_id, "deliveryId": delivery_id})),
                )
                .await;
            self.authorized(&session, authorization).await.map(|_| ())
        };
        if viewed.is_err() {
            // Unconfirmed is never shown: `open_whisp` must authorize it again.
            self.release_whisp_impl(delivery_id).await?;
        }
        viewed
    }

    pub(crate) async fn release_whisp_impl(&self, delivery_id: String) -> Result<(), CoreError> {
        let record = {
            let mut opened = self.opened.lock().map_err(|_| poisoned())?;
            let record = opened.remove(&delivery_id);
            // In the same critical section, so an acknowledgment always finds
            // the whisp in one of the two registries.
            if let Some(record) = &record {
                self.released
                    .lock()
                    .map_err(|_| poisoned())?
                    .insert(delivery_id.clone(), record.target.clone());
            }
            record
        };
        let Some(record) = record else {
            return Ok(());
        };
        remove_plaintext(&record.plaintext).await?;
        // Waits for an acknowledgment recording its receipt right now.
        if *record.target.view.lock().await == ViewState::Unacknowledged {
            return Ok(());
        }
        self.released
            .lock()
            .map_err(|_| poisoned())?
            .remove(&delivery_id);
        let session = self.active_session().await?;
        if session.account.id != record.target.device.user_id {
            return Err(CoreError::AccountChanged {
                operation: "whisp cleanup".into(),
            });
        }
        // No viewer holds it now: mark read (if still pending) and clean up.
        self.deliver_receipt(&session, &delivery_id).await
    }

    /// The opened or released whisp `delivery_id`, for acknowledging it.
    fn view_target(&self, delivery_id: &str) -> Result<Option<ViewTarget>, CoreError> {
        let opened = self.opened.lock().map_err(|_| poisoned())?;
        if let Some(record) = opened.get(delivery_id) {
            return Ok(Some(record.target.clone()));
        }
        // Lock order: `opened`, then `released` (as in `release_whisp`).
        let released = self.released.lock().map_err(|_| poisoned())?;
        Ok(released.get(delivery_id).cloned())
    }

    /// Hides pending receipts from listings, also those from a previous launch.
    pub(crate) fn remember_receipts(
        &self,
        epoch: u64,
        pending: Vec<String>,
    ) -> Result<(), CoreError> {
        self.in_account(epoch, "loading view receipts", || {
            let mut acknowledged = self.acknowledged.lock().map_err(|_| poisoned())?;
            for delivery_id in pending {
                if !acknowledged.contains(&delivery_id) {
                    acknowledged.insert(delivery_id);
                }
            }
            Ok(())
        })
    }

    fn cached_delivery(&self, delivery_id: &str) -> Result<Option<Delivery>, CoreError> {
        Ok(self
            .deliveries
            .lock()
            .map_err(|_| poisoned())?
            .get(delivery_id)
            .cloned())
    }

    pub(crate) fn mls_config(&self, session: &ActiveSession, device: &Device) -> String {
        device.mls_config(
            &session.cookie,
            self.api.base_url(),
            self.config.allow_cleartext,
        )
    }

    /// Authenticated descriptor under the device lease: local first, then one
    /// conversation sync (`readConversationDescriptor`).
    async fn descriptor(
        &self,
        session: &ActiveSession,
        device: &Device,
        conversation_id: &str,
        message_id: &str,
    ) -> Result<Option<Descriptor>, CoreError> {
        let config = self.mls_config(session, device);
        let lease = device::lease(&device.root).await?;
        let result: Result<Option<Value>, CoreError> = async {
            if let Some(text) = whisp_mls::read_native_descriptor(
                config.clone(),
                conversation_id.into(),
                message_id.into(),
            )
            .await?
            {
                return Ok(Some(
                    serde_json::from_str(&text).map_err(|_| descriptor_invalid())?,
                ));
            }
            let synced =
                whisp_mls::sync_native_conversation(config, conversation_id.into()).await?;
            let mut all: Option<BTreeMap<String, Value>> =
                serde_json::from_str(&synced).map_err(|_| descriptor_invalid())?;
            Ok(all.as_mut().and_then(|all| all.remove(message_id)))
        }
        .await;
        drop(lease);
        let value = self.authorized(session, result).await?;
        value
            .map(|value| serde_json::from_value(value).map_err(|_| descriptor_invalid()))
            .transpose()
    }

    /// Downloads ciphertext into the cache and decrypts it to `plaintext`.
    /// The ciphertext is always removed; plaintext only exists on success.
    async fn decrypt(
        &self,
        url: &str,
        key: &str,
        plaintext: &std::path::Path,
    ) -> Result<(), CoreError> {
        let ciphertext_dir = self.config.ciphertext_dir();
        let directory = ciphertext_dir.clone();
        blocking(move || {
            fs::create_dir_all(&directory)
                .map_err(|e| CoreError::storage("ciphertext directory creation", e))
        })
        .await?;
        let ciphertext = ciphertext_dir.join(format!("{}.age", whisp_mls::new_id()));
        self.api.download(url, &ciphertext).await?;
        let decrypted = whisp_mls::decrypt_attachment(
            ciphertext.to_string_lossy().into_owned(),
            plaintext.to_string_lossy().into_owned(),
            key.to_owned(),
        )
        .await;
        let removed = blocking(move || match fs::remove_file(&ciphertext) {
            Err(error) if error.kind() != std::io::ErrorKind::NotFound => {
                Err(CoreError::storage("ciphertext removal", error))
            }
            _ => Ok(()),
        })
        .await;
        decrypted?;
        removed
    }
}

pub(crate) fn media_kind(mime_type: Option<&str>) -> Option<MediaKind> {
    let mime = mime_type?;
    if mime.starts_with("image/") {
        Some(MediaKind::Photo)
    } else if mime.starts_with("video/") {
        Some(MediaKind::Video)
    } else {
        None
    }
}

fn plaintext_name(kind: MediaKind) -> String {
    let extension = match kind {
        MediaKind::Photo => "jpg",
        MediaKind::Video => "mp4",
    };
    format!("{}.{extension}", whisp_mls::new_id())
}

async fn remove_plaintext(path: &std::path::Path) -> Result<(), CoreError> {
    let path = path.to_path_buf();
    blocking(move || match fs::remove_file(&path) {
        Err(error) if error.kind() != std::io::ErrorKind::NotFound => {
            Err(CoreError::storage("plaintext removal", error))
        }
        _ => Ok(()),
    })
    .await
}

fn mismatch(reason: &str) -> CoreError {
    CoreError::ProtocolFailure {
        operation: "Opening this whisp".into(),
        reason: reason.into(),
    }
}

fn descriptor_invalid() -> CoreError {
    CoreError::ProtocolFailure {
        operation: "Opening this whisp".into(),
        reason: "the media key record is invalid. It remains unread".into(),
    }
}

fn poisoned() -> CoreError {
    CoreError::storage("inbox state", "the in-memory inbox state is poisoned")
}

#[cfg(test)]
impl OpenedRecord {
    /// A record that only pins `plaintext` (for purge tests).
    pub(crate) fn pinned(plaintext: PathBuf) -> Self {
        Self {
            target: ViewTarget {
                whisp: OpenedWhisp {
                    delivery_id: "delivery".into(),
                    message_id: "message".into(),
                    sender_id: "sender".into(),
                    media_kind: MediaKind::Photo,
                    plaintext_path: plaintext.to_string_lossy().into_owned(),
                    group_id: None,
                    duration_ms: None,
                },
                device: Device {
                    user_id: "user".into(),
                    device_id: "device".into(),
                    root: PathBuf::from("/nonexistent"),
                    storage_key: String::new(),
                },
                conversation_id: None,
                view: Arc::new(tokio::sync::Mutex::new(ViewState::Unacknowledged)),
            },
            plaintext,
        }
    }
}

#[cfg(test)]
#[path = "inbox_tests.rs"]
mod tests;
