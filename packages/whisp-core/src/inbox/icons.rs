//! Photo or video icons of listed whisps. A refresh publishes its rows first;
//! one task then reads or syncs what the icons need and updates the published
//! rows in place. Display metadata only: opening a whisp never depends on it.
use super::{Delivery, Descriptor, ENCRYPTED_MIME, KindSync, media_kind, poisoned};
use crate::{
    CoreError, MediaKind, WhispCore,
    client::blocking,
    device::{self, Device, DeviceAccess},
    friends::PendingMarkers,
    session::ActiveSession,
};
use serde_json::Value;
use std::{
    collections::{BTreeMap, HashMap},
    time::Duration,
};
use tokio::task::JoinHandle;
use whisp_mls::MlsError;

/// How long new rows may wait for kinds already on this device.
/// Unoptimized debug builds run post-quantum ML-KEM decapsulation more slowly
/// under parallel test load, so give debug builds extra headroom.
#[cfg(not(debug_assertions))]
const LOCAL_READ: Duration = Duration::from_millis(100);
#[cfg(debug_assertions)]
const LOCAL_READ: Duration = Duration::from_millis(500);

/// Whisps of one direct conversation whose media kind is not known yet.
type Unknown = (String, Vec<Delivery>);

/// The single icon task and what it does next.
#[derive(Default)]
pub(crate) struct Icons {
    next: Option<IconWork>,
    task: Option<JoinHandle<()>>,
}

/// What one refresh left to load for the rows it published.
pub(crate) struct IconWork {
    pub session: ActiveSession,
    pub epoch: u64,
    pub mark: usize,
    pub sync: KindSync,
    pub device: Option<Value>,
    pub markers: PendingMarkers,
}

#[cfg(test)]
impl Icons {
    /// No icon work is running or waiting.
    pub(crate) fn idle(&self) -> bool {
        self.next.is_none() && self.task.is_none()
    }
}

impl WhispCore {
    /// Loads icons in the background. Newer work replaces older work that is
    /// waiting, because it lists the same rows or their successors.
    pub(super) fn load_icons(&self, mut work: IconWork) {
        let (Some(core), Ok(mut icons)) = (self.this.upgrade(), self.icons.lock()) else {
            return;
        };
        // A poll must not cancel the retry an explicit refresh asked for.
        if let Some(waiting) = &icons.next
            && waiting.epoch == work.epoch
            && waiting.sync == KindSync::All
        {
            work.sync = KindSync::All;
        }
        icons.next = Some(work);
        // Finished without clearing itself: it panicked.
        if icons.task.as_ref().is_none_or(JoinHandle::is_finished) {
            icons.task = Some(tokio::spawn(async move {
                while let Some(work) = core.next_icons() {
                    if core.run_icons(work).await.is_err() {
                        core.lists_updated();
                    }
                }
            }));
        }
    }

    /// The next work, or `None` after retiring the task under the same lock,
    /// so a refresh publishing right now starts a new one.
    fn next_icons(&self) -> Option<IconWork> {
        let mut icons = self.icons.lock().ok()?;
        let next = icons.next.take();
        if next.is_none() {
            icons.task = None;
        }
        next
    }

    async fn run_icons(&self, mut work: IconWork) -> Result<(), CoreError> {
        // The account changed while this waited.
        if self.account_epoch() != work.epoch {
            return Ok(());
        }
        let markers = std::mem::take(&mut work.markers);
        if work.sync == KindSync::All {
            self.unverified.lock().map_err(|_| poisoned())?.clear();
        }
        self.publish_markers(
            &work.session,
            work.epoch,
            work.mark,
            work.device.as_ref(),
            markers,
        )
        .await?;
        let unknown = {
            let items = self.inbox.latest().unwrap_or_default();
            let deliveries = self.deliveries.lock().map_err(|_| poisoned())?;
            let listed = items.iter().filter(|item| item.media_kind.is_none());
            by_conversation(listed.filter_map(|item| deliveries.get(&item.delivery_id)))
        };
        if unknown.is_empty() {
            return Ok(());
        }
        let device = self.device(&work.session, DeviceAccess::Existing).await?;
        for unknown in unknown {
            if !self.sync_kinds(&work, &device, unknown).await? {
                break;
            }
        }
        Ok(())
    }

    /// Kinds this device already verified, for the first publication of
    /// `deliveries`. Rows never wait for long: while a send holds the device
    /// lease, `load_icons` finds the kinds later.
    pub(super) async fn local_kinds(
        &self,
        session: &ActiveSession,
        deliveries: &[Delivery],
    ) -> HashMap<String, MediaKind> {
        let known = self.known_kinds();
        let unknown = by_conversation(
            deliveries
                .iter()
                .filter(|d| !known.contains_key(&d.message_id)),
        );
        if unknown.is_empty() {
            return HashMap::new();
        }
        tokio::time::timeout(LOCAL_READ, self.read_kinds(session, &unknown))
            .await
            .ok()
            .and_then(Result::ok)
            .unwrap_or_default()
    }

    /// The device lease for one step of icon work. The identity may have been
    /// reset since the last step, which must not write into its successor.
    async fn icon_lease(
        &self,
        device: &Device,
    ) -> Result<std::sync::Arc<whisp_mls::DeviceLease>, CoreError> {
        let lease = device::lease(&device.root).await?;
        let guard = std::sync::Arc::clone(&lease);
        let device = device.clone();
        blocking(move || {
            let _guard = guard;
            device.check_manifest()
        })
        .await?;
        Ok(lease)
    }

    /// Reads authenticated local descriptors, without the network.
    async fn read_kinds(
        &self,
        session: &ActiveSession,
        unknown: &[Unknown],
    ) -> Result<HashMap<String, MediaKind>, CoreError> {
        let device = self.device(session, DeviceAccess::Existing).await?;
        let config = self.mls_config(session, &device);
        let lease = self.icon_lease(&device).await?;
        let unknown = unknown.to_vec();
        blocking(move || {
            let _lease = lease;
            let mut kinds = HashMap::new();
            for (conversation, deliveries) in &unknown {
                let ids: Vec<String> = deliveries.iter().map(|d| d.message_id.clone()).collect();
                let descriptors =
                    whisp_mls::read_native_descriptors_locked(&_lease, &config, conversation, &ids)
                        .unwrap_or_default();
                for (delivery, text) in deliveries.iter().zip(descriptors) {
                    let descriptor = text.and_then(|text| serde_json::from_str(&text).ok());
                    if let Some(kind) = descriptor.and_then(|d| verified_kind(delivery, &d)) {
                        kinds.insert(delivery.message_id.clone(), kind);
                    }
                }
            }
            Ok(kinds)
        })
        .await
    }

    /// Syncs one conversation and publishes its kinds. The device lease is
    /// held for this conversation only, so opening or sending a whisp waits
    /// for one sync at most. Returns whether to go on: not after a lost
    /// connection, nor when a newer refresh is waiting.
    async fn sync_kinds(
        &self,
        work: &IconWork,
        device: &Device,
        (conversation, mut deliveries): Unknown,
    ) -> Result<bool, CoreError> {
        {
            let tried = self.unverified.lock().map_err(|_| poisoned())?;
            deliveries.retain(|d| !tried.contains(&d.message_id));
        }
        if deliveries.is_empty() {
            return Ok(true);
        }
        let lease = self.icon_lease(device).await?;
        if self.account_epoch() != work.epoch {
            return Ok(false);
        }
        let config = self.mls_config(&work.session, device);
        let synced = blocking(move || {
            let _lease = lease;
            let result =
                whisp_mls::sync_native_conversation_locked(&_lease, &config, &conversation);
            if let Err(MlsError::ConversationStateLost {
                conversation_id, ..
            }) = &result
            {
                let _ = whisp_mls::recover_native_conversation_locked(
                    &_lease,
                    &config,
                    conversation_id,
                );
            }
            Ok(result)
        })
        .await?;
        if matches!(synced, Err(MlsError::Transport)) {
            // The server's list version won't change when connectivity returns.
            // Retry on the next poll without marking these icons as unavailable.
            self.lists_updated();
            return Ok(false);
        }
        let descriptors: BTreeMap<String, Value> = synced
            .ok()
            .and_then(|text| serde_json::from_str::<Option<_>>(&text).ok())
            .flatten()
            .unwrap_or_default();
        let mut kinds = HashMap::new();
        let mut missing = Vec::new();
        for delivery in &deliveries {
            let descriptor = descriptors
                .get(&delivery.message_id)
                .and_then(|value| serde_json::from_value(value.clone()).ok());
            match descriptor.and_then(|d| verified_kind(delivery, &d)) {
                Some(kind) => drop(kinds.insert(delivery.message_id.clone(), kind)),
                None => missing.push(delivery.message_id.clone()),
            }
        }
        self.publish_kinds(work.epoch, kinds, &missing).await?;
        let superseded = self.icons.lock().is_ok_and(|icons| icons.next.is_some());
        Ok(!superseded)
    }

    /// Fills `kinds` into the rows published now, whatever changed them since
    /// (a view, a block, a newer refresh): it adds, removes and reorders none.
    /// Polls do not sync `missing` whisps again.
    async fn publish_kinds(
        &self,
        epoch: u64,
        kinds: HashMap<String, MediaKind>,
        missing: &[String],
    ) -> Result<(), CoreError> {
        let record = || {
            let mut unverified = self.unverified.lock().map_err(|_| poisoned())?;
            unverified.extend(missing.iter().cloned());
            Ok(())
        };
        if kinds.is_empty() {
            return self.in_account(epoch, "media kinds", record);
        }
        self.update_lists(epoch, "media kinds", || {
            record()?;
            if let Some(mut items) = self.inbox.latest() {
                for item in &mut items {
                    item.media_kind = item
                        .media_kind
                        .or_else(|| kinds.get(&item.message_id).copied());
                }
                self.inbox.publish(items);
                self.publish_views();
            }
            Ok(())
        })
        .await
    }

    /// Kinds of the rows shown now, by message ID, so a refresh keeps them.
    pub(super) fn known_kinds(&self) -> HashMap<String, MediaKind> {
        let items = self.inbox.latest().unwrap_or_default();
        items
            .into_iter()
            .filter_map(|item| Some((item.message_id, item.media_kind?)))
            .collect()
    }
}

/// Encrypted direct whisps per conversation, in the order given.
fn by_conversation<'a>(deliveries: impl Iterator<Item = &'a Delivery>) -> Vec<Unknown> {
    let mut unknown: Vec<Unknown> = Vec::new();
    let mut positions: HashMap<&str, usize> = HashMap::new();
    for delivery in deliveries {
        if delivery.group_id.is_some() || delivery.mime_type.as_deref() != Some(ENCRYPTED_MIME) {
            continue;
        }
        let Some(conversation) = &delivery.conversation_id else {
            continue;
        };
        let position = *positions.entry(conversation).or_insert_with(|| {
            unknown.push((conversation.clone(), Vec::new()));
            unknown.len() - 1
        });
        unknown[position].1.push(delivery.clone());
    }
    unknown
}

/// The authenticated kind, if `descriptor` describes exactly this delivery.
fn verified_kind(delivery: &Delivery, descriptor: &Descriptor) -> Option<MediaKind> {
    (descriptor.message_id == delivery.message_id
        && descriptor.sender_id == delivery.sender_id
        && descriptor.group_id.is_none())
    .then(|| media_kind(Some(&descriptor.mime_type)))
    .flatten()
}

#[cfg(test)]
#[path = "icons_tests.rs"]
mod tests;
