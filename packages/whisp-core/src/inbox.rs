//! Received whisps: inbox listing, opening (decrypt to a private file), and
//! view acknowledgment, with the checks of the removed Expo app
//! (`apps/expo/src/utils/mls-media.ts` in git history): opening always reauthorizes the delivery with the server, checks message,
//! sender and group IDs against the authenticated descriptor, then claims
//! one display on the server only when the viewer requests it.
use crate::{
    CoreError, MediaKind, WhispCore,
    client::blocking,
    device::{self, Device, DeviceAccess},
    friends::FriendResponse,
    session::ActiveSession,
    wake::AsyncMutex,
};
use serde::{Deserialize, Serialize};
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
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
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

/// A decrypted whisp prepared for a possible display.
///
/// `plaintext_path` is private. Claim with `confirm_unviewed`, display it, call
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
    /// Keep group and sender namespaces distinct, even when their IDs coincide.
    pub(crate) fn conversation(&self) -> (bool, &str) {
        match self.group_id.as_deref() {
            Some(group) => (true, group),
            None => (false, &self.sender_id),
        }
    }

    pub(crate) fn encrypted_url(&self) -> Option<&str> {
        (self.mime_type.as_deref() == Some(ENCRYPTED_MIME)).then_some(&self.file_url)
    }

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
    view: Arc<View>,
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
    /// Shown, and the view receipt is recorded (or, when it could not be
    /// saved, listed in `unrecorded_views` and the server told directly).
    Acknowledged,
    /// A `confirm_unviewed` failed or was cancelled before it claimed the
    /// view: its plaintext is being released, so nothing may claim, show or
    /// acknowledge this preparation. A new `open_whisp` prepares it again.
    Abandoned,
}

/// One preparation's view. A claim or acknowledgment holds `busy` across its
/// requests, so `release_whisp` waits for one in progress before deciding on
/// cleanup. `state` changes only under `busy` but is never held across an
/// await, so a registry lookup reads it reliably even while `busy` is held or
/// already handed to a queued waiter that has not run yet.
pub(crate) struct View {
    busy: AsyncMutex<()>,
    state: std::sync::Mutex<ViewState>,
}

impl View {
    fn new() -> Arc<Self> {
        Arc::new(Self {
            busy: AsyncMutex::new(()),
            state: std::sync::Mutex::new(ViewState::Unacknowledged),
        })
    }

    fn state(&self) -> ViewState {
        // A plain value cannot be left inconsistent by a panic.
        *self
            .state
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner)
    }

    /// Call only while holding `busy`.
    fn set(&self, state: ViewState) {
        *self
            .state
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner) = state;
    }

    /// Abandoned by a failed claim, possibly not released yet. Terminal, so
    /// this never waits for a claim or acknowledgment in flight.
    fn abandoned(&self) -> bool {
        self.state() == ViewState::Abandoned
    }
}

/// How `open_whisp` tried to register its preparation.
enum Inserted {
    /// This preparation, now registered.
    New,
    /// An abandoned preparation, unregistered: its plaintext is removed and
    /// the insert retried, so nothing awaits after the new one is registered.
    Unregistered(PathBuf),
    /// A concurrent open's preparation, already registered.
    Existing(OpenedWhisp),
}

/// The view held by one `confirm_unviewed`. Dropped while the view is still
/// unclaimed (any failure, cancellation or panic), it abandons the view
/// before unlocking, so a claim waiting on the same view gives up instead of
/// claiming plaintext the failed claim's release deletes.
struct Claiming {
    view: Arc<View>,
    _busy: tokio::sync::OwnedMutexGuard<()>,
}

impl Claiming {
    fn claimed(self) {
        self.view.set(ViewState::Acknowledged);
    }
}

impl Drop for Claiming {
    fn drop(&mut self) {
        // Runs before `_busy` unlocks.
        if self.view.state() == ViewState::Unacknowledged {
            self.view.set(ViewState::Abandoned);
        }
    }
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
            self.api.query::<Vec<FriendResponse>>(
                &session.cookie,
                "friends.list",
                self.friend_input(device.clone())
            ),
        );
        let mut deliveries = self.authorized(&session, deliveries).await?;
        let friend_rows = self
            .resolve_friend_rows(&session, friends, device.as_ref(), epoch, mark)
            .await?;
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
        self.update_lists(epoch, "inbox refresh", || {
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
                    !acknowledged.viewed(&item.delivery_id)
                        && !forgets.hides_sender(&item.sender_id)
                })
                .collect();
            let deliveries: Vec<Delivery> = deliveries
                .into_iter()
                .filter(|d| {
                    !acknowledged.viewed(&d.delivery_id) && !forgets.hides_sender(&d.sender_id)
                })
                .collect();
            self.publish_group_inboxes(&deliveries, &names)?;
            if let Ok(mut prefetch) = self.prefetch.lock() {
                prefetch.update(&self.api, &deliveries);
            }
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
        .await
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
            self.lists_updated();
            return kinds;
        };
        let Ok(lease) = device::lease(&device.root).await else {
            self.lists_updated();
            return kinds;
        };
        let config = self.mls_config(session, &device);
        for (conversation, messages) in &wanted {
            // The conversation's state is decrypted once for all its whisps.
            let cached = whisp_mls::read_native_descriptors(
                config.clone(),
                (*conversation).into(),
                messages.iter().map(|d| d.message_id.clone()).collect(),
            )
            .await
            .unwrap_or_default();
            // `Some` once this conversation synced, successfully or not.
            let mut synced: Option<Option<BTreeMap<String, Value>>> = None;
            for (index, delivery) in messages.iter().enumerate() {
                let mut descriptor = cached
                    .get(index)
                    .cloned()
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
                // An abandoned preparation is prepared again: the insert below replaces it.
                Some(open) if open.target.device.user_id == session.account.id => {
                    if !open.target.view.abandoned() {
                        return Ok(open.target.whisp.clone());
                    }
                    None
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
        // Removed unless the viewer receives it below, including when this
        // open is cancelled (`download` and `decrypt` clean up before here).
        let unclaimed = Unclaimed(Some(plaintext.clone()));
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
                view: View::new(),
            },
        };
        loop {
            let inserted = match self.insert_opened(epoch, &record) {
                Ok(inserted) => inserted,
                Err(error) => {
                    remove_plaintext(&plaintext).await?;
                    return Err(error);
                }
            };
            match inserted {
                // Nothing awaits from registering to returning, so a
                // cancelled open never leaves a preparation no viewer has.
                Inserted::New => {
                    unclaimed.claimed();
                    return Ok(whisp);
                }
                Inserted::Existing(existing) => {
                    remove_plaintext(&plaintext).await?;
                    return Ok(existing);
                }
                // Its failed claim's release no longer finds it, so its
                // plaintext is removed here, also if this open is cancelled.
                Inserted::Unregistered(stale) => {
                    let pending = Unclaimed(Some(stale.clone()));
                    // Exercise cancellation even if the filesystem worker
                    // finishes before its first poll on a fast runner.
                    #[cfg(test)]
                    tokio::task::yield_now().await;
                    remove_plaintext(&stale).await?;
                    pending.claimed();
                }
            }
        }
    }

    /// Registers `record` unless the whisp was viewed in the meantime or a
    /// concurrent open's preparation is already registered. Never touches
    /// the filesystem: the caller removes plaintext outside these locks.
    fn insert_opened(&self, epoch: u64, record: &OpenedRecord) -> Result<Inserted, CoreError> {
        let delivery_id = &record.target.whisp.delivery_id;
        self.in_account(epoch, "opening a whisp", || {
            // Viewed while this open was in flight (acknowledgment records it
            // under the same epoch lock).
            if self
                .acknowledged
                .lock()
                .map_err(|_| poisoned())?
                .viewed(delivery_id)
            {
                return Err(crate::receipts::already_viewed());
            }
            let mut opened = self.opened.lock().map_err(|_| poisoned())?;
            match opened.entry(delivery_id.clone()) {
                // A concurrent open of the same delivery won: keep one plaintext.
                std::collections::hash_map::Entry::Occupied(existing)
                    if !existing.get().target.view.abandoned() =>
                {
                    return Ok(Inserted::Existing(existing.get().target.whisp.clone()));
                }
                // A failed claim abandoned it and has not released it yet.
                std::collections::hash_map::Entry::Occupied(existing) => {
                    return Ok(Inserted::Unregistered(existing.remove().plaintext));
                }
                std::collections::hash_map::Entry::Vacant(slot) => {
                    slot.insert(record.clone());
                }
            }
            // Opened again after an unseen release: this record replaces it.
            self.released
                .lock()
                .map_err(|_| poisoned())?
                .remove(delivery_id);
            Ok(Inserted::New)
        })
    }

    pub(crate) async fn acknowledge_viewed_impl(
        &self,
        delivery_id: String,
    ) -> Result<(), CoreError> {
        let epoch = self.account_epoch();
        let Some(target) = self.view_target(&delivery_id)? else {
            return self.not_opened(&delivery_id);
        };
        let first = {
            let busy = target.view.busy.lock().await;
            let state = target.view.state();
            if state == ViewState::Abandoned {
                // Never claimed, and its plaintext is being released.
                drop(busy);
                return self.not_opened(&delivery_id);
            }
            let first = state == ViewState::Unacknowledged;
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
                    self.view_without_receipt(&target).await?;
                    return Err(error);
                }
                target.view.set(ViewState::Acknowledged);
            }
            drop(busy);
            first
        };
        self.forget_release(&delivery_id, &target.view)?;
        if first {
            // Under the epoch lock, so the read-modify-write of the snapshots
            // cannot interleave with a refresh publishing or reach the next
            // account. After an account switch the receipt still stands;
            // only the local updates are skipped.
            let updated = self.hide_viewed(epoch, &target.whisp).await;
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

    /// Acknowledging a whisp with no claimable preparation.
    fn not_opened(&self, delivery_id: &str) -> Result<(), CoreError> {
        // Closing immediately after claim can finish cleanup before the
        // native display callback runs.
        if self
            .acknowledged
            .lock()
            .map_err(|_| poisoned())?
            .viewed(delivery_id)
        {
            return Ok(());
        }
        Err(CoreError::NotFound {
            what: "This opened whisp".into(),
        })
    }

    /// Forgets the release of `view`, never one of a later preparation.
    fn forget_release(&self, delivery_id: &str, view: &Arc<View>) -> Result<(), CoreError> {
        let mut released = self.released.lock().map_err(|_| poisoned())?;
        if released
            .get(delivery_id)
            .is_some_and(|target| Arc::ptr_eq(&target.view, view))
        {
            released.remove(delivery_id);
        }
        Ok(())
    }

    /// A whisp shown without a durable receipt: never open it again in this
    /// process, and tell the server now, as the receipt would. Best effort,
    /// and only while its own account is signed in: a failed mark only means
    /// another device could still open it.
    async fn view_without_receipt(&self, target: &ViewTarget) -> Result<(), CoreError> {
        let delivery_id = &target.whisp.delivery_id;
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
            let _ = self.authorized(&session, marked).await;
        }
        Ok(())
    }

    async fn hide_viewed(&self, epoch: u64, whisp: &OpenedWhisp) -> Result<(), CoreError> {
        let delivery_id = whisp.delivery_id.clone();
        self.update_lists(epoch, "acknowledging a whisp", || {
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
            if let Some(group) = &whisp.group_id {
                self.decrement_group_unread(group);
                self.update_group_inbox(group, |item| item.delivery_id != delivery_id)?;
            }
            drop(acknowledged);
            self.publish_views();
            Ok(())
        })
        .await
    }

    pub(crate) async fn confirm_unviewed_impl(&self, delivery_id: String) -> Result<(), CoreError> {
        let target = self
            .opened
            .lock()
            .map_err(|_| poisoned())?
            .get(&delivery_id)
            .map(|record| record.target.clone())
            .ok_or_else(|| CoreError::input("claiming a view", "prepare the whisp first"))?;
        let busy = target.view.busy.lock_owned().await;
        match target.view.state() {
            ViewState::Unacknowledged => {}
            // A duplicate viewer must not release the winner's plaintext.
            ViewState::Acknowledged => return Err(crate::receipts::already_viewed()),
            // An earlier claim failed and is releasing this plaintext.
            ViewState::Abandoned => {
                return Err(CoreError::input(
                    "claiming a view",
                    "prepare the whisp first",
                ));
            }
        }
        let unshown = Unshown::new(self, delivery_id, &target.view)?;
        let view = Claiming {
            view: Arc::clone(&target.view),
            _busy: busy,
        };
        let result = self.confirm_prepared(target, view).await;
        if result.is_err() {
            unshown.release().await?;
        }
        unshown.received();
        result
    }

    async fn confirm_prepared(&self, target: ViewTarget, view: Claiming) -> Result<(), CoreError> {
        let epoch = self.account_epoch();
        let session = self.active_session().await?;
        if target.device.user_id != session.account.id {
            return Err(CoreError::AccountChanged {
                operation: "claiming a view".into(),
            });
        }
        let delivery_id = &target.whisp.delivery_id;
        if self
            .receipt_pending(&session.account.id, delivery_id)
            .await?
        {
            self.hide_viewed(epoch, &target.whisp).await?;
            return Err(crate::receipts::already_viewed());
        }
        // Closing and reopening the same delivery creates a different view.
        // A stale viewer must neither claim nor delete the replacement.
        if !self
            .opened
            .lock()
            .map_err(|_| poisoned())?
            .get(delivery_id)
            .is_some_and(|record| Arc::ptr_eq(&record.target.view, &target.view))
        {
            return Err(CoreError::input(
                "claiming a view",
                "prepare the whisp first",
            ));
        }
        // From the request on, the server may consume the only view. Its
        // receipt and hiding finish even if the viewer leaves.
        self.to_completion("claiming a view", move |core| async move {
            core.claim_and_hide(target, view, session, epoch).await
        })
        .await
    }

    /// `confirm_unviewed` from the claim on, run to completion.
    async fn claim_and_hide(
        &self,
        target: ViewTarget,
        view: Claiming,
        session: ActiveSession,
        epoch: u64,
    ) -> Result<(), CoreError> {
        if let Err(error) = self.claim_view(&target, &session).await {
            drop(view);
            if matches!(
                &error,
                CoreError::Server {
                    failure: Some(crate::FailureReason::AlreadyViewed),
                    ..
                }
            ) {
                self.hide_viewed(epoch, &target.whisp).await?;
            }
            return Err(error);
        }
        view.claimed();
        // Publish before display. A close racing the first frame can now
        // finish cleanup without depending on the native display callback.
        self.hide_viewed(epoch, &target.whisp).await
    }

    async fn claim_view(
        &self,
        target: &ViewTarget,
        session: &ActiveSession,
    ) -> Result<(), CoreError> {
        #[derive(Deserialize)]
        struct Claim {
            claimed: bool,
        }

        let delivery_id = &target.whisp.delivery_id;
        // Never persist this nonce. A lost response can be retried within this
        // call, but a later viewer (even on this phone) needs a new claim.
        let input = json!({
            "deliveryId": delivery_id,
            "deviceId": target.device.device_id,
            "attemptId": whisp_mls::new_id(),
        });
        let request = || {
            self.api
                .mutate::<Claim>(&session.cookie, "mls.claimView", input.clone())
        };
        let response = match request().await {
            Err(
                CoreError::Network { .. }
                | CoreError::Server {
                    status: 500..=599, ..
                },
            ) => request().await,
            other => other,
        };
        if !self.authorized(session, response).await?.claimed {
            return Err(crate::receipts::already_viewed());
        }
        self.ensure_device_current(&target.device, "claiming a view")
            .await?;
        // If the app exits between claim and first frame, the next refresh
        // can still retire the key and clean up the remote file.
        let receipt = crate::receipts::Receipt::new(
            delivery_id,
            &target.whisp.message_id,
            &target.device.device_id,
            target.conversation_id.as_deref(),
        );
        if self
            .record_receipt(&session.account.id, receipt)
            .await
            .is_err()
        {
            // The claim consumed the only view: show it once rather than lose it.
            self.view_without_receipt(target).await?;
        }
        Ok(())
    }

    pub(crate) async fn release_whisp_impl(&self, delivery_id: String) -> Result<(), CoreError> {
        self.release_view(delivery_id, None).await
    }

    async fn release_view(
        &self,
        delivery_id: String,
        expected: Option<&Arc<View>>,
    ) -> Result<(), CoreError> {
        let record = {
            let mut opened = self.opened.lock().map_err(|_| poisoned())?;
            if let Some(view) = expected
                && let Some(record) = opened.get(&delivery_id)
                && !Arc::ptr_eq(&record.target.view, view)
            {
                return Ok(());
            }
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
        // Waits for an acknowledgment or claim in progress right now.
        drop(record.target.view.busy.lock().await);
        let state = record.target.view.state();
        if state != ViewState::Unacknowledged {
            self.forget_release(&delivery_id, &record.target.view)?;
        }
        if state != ViewState::Acknowledged {
            return Ok(());
        }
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

    /// Decrypts a prefetched download from memory, or streams the download
    /// through decryption. Ciphertext is never written to disk; plaintext
    /// only exists on success.
    async fn decrypt(
        &self,
        url: &str,
        key: &str,
        plaintext: &std::path::Path,
    ) -> Result<(), CoreError> {
        let warm = self
            .prefetch
            .lock()
            .ok()
            .and_then(|mut cache| cache.take(url));
        let bytes = match warm {
            Some(job) => job.await.ok().flatten(),
            None => None,
        };
        if let Some(bytes) = bytes {
            return crate::api::Decryption::bytes(bytes, key.to_owned(), plaintext)
                .finish()
                .await;
        }
        self.api.download_decrypted(url, key, plaintext).await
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

/// A claim whose viewer has not received the result: when dropped first (the
/// viewer left), the whisp is released, so plaintext no viewer receives is
/// deleted and a completed claim is cleaned up. Release waits for the claim.
struct Unshown {
    core: Arc<WhispCore>,
    delivery_id: Option<String>,
    view: Arc<View>,
    runtime: tokio::runtime::Handle,
}

impl Unshown {
    fn new(core: &WhispCore, delivery_id: String, view: &Arc<View>) -> Result<Self, CoreError> {
        let core = core.this.upgrade().ok_or_else(|| {
            CoreError::storage(
                "claiming a view",
                "whisp core was released during the claim",
            )
        })?;
        let runtime = tokio::runtime::Handle::try_current()
            .map_err(|error| CoreError::storage("claiming a view", error))?;
        Ok(Self {
            core,
            delivery_id: Some(delivery_id),
            view: Arc::clone(view),
            runtime,
        })
    }

    async fn release(&self) -> Result<(), CoreError> {
        if let Some(id) = &self.delivery_id {
            self.core.release_view(id.clone(), Some(&self.view)).await?;
        }
        Ok(())
    }

    fn received(mut self) {
        self.delivery_id = None;
    }
}

impl Drop for Unshown {
    fn drop(&mut self) {
        // Dropped wherever the foreign caller frees the call: spawn on the
        // runtime captured while it ran.
        if let Some(delivery_id) = self.delivery_id.take() {
            let core = Arc::clone(&self.core);
            let view = Arc::clone(&self.view);
            drop(
                self.runtime
                    .spawn(async move { core.release_view(delivery_id, Some(&view)).await }),
            );
        }
    }
}

/// Plaintext no viewer has received yet: removed when dropped unclaimed.
struct Unclaimed(Option<std::path::PathBuf>);

impl Unclaimed {
    fn claimed(mut self) {
        self.0 = None;
    }
}

impl Drop for Unclaimed {
    fn drop(&mut self) {
        let (Some(path), Ok(runtime)) = (self.0.take(), tokio::runtime::Handle::try_current())
        else {
            return;
        };
        drop(runtime.spawn_blocking(move || fs::remove_file(path)));
    }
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
                view: View::new(),
            },
            plaintext,
        }
    }
}

#[cfg(test)]
#[path = "inbox_tests.rs"]
mod tests;
