//! Derived, push-based view state: friend rows (the rules of the removed Expo
//! app's `hooks/useFriendRows.ts`, in git history) and badge counts. Recomputed from the latest
//! friends, inbox, outbox, groups, and requests snapshots whenever one changes.
use crate::{
    CoreError, FailureReason, Friend, FriendActivity, InboxCountsListener, InboxItem, MediaKind,
    OutboxItem, OutboxStatus, PendingSendState, RecipientStatus, SessionState, Subscription,
    WhispCore,
    friends::{FriendRow, SentDelivery},
    sent_kinds::SentKinds,
};
use std::{
    collections::{HashMap, HashSet},
    sync::Arc,
    time::SystemTime,
};

/// A user dropped from the local snapshots in this account epoch.
#[derive(Debug, Clone)]
pub(crate) enum Forgotten {
    /// Hides their whisps, requests, and friend row.
    Blocked(String),
    /// Hides only their friend row.
    Unfriended(String),
}

/// Users forgotten after a fetch's `forget_mark`, to filter from its results.
#[derive(Debug, Default)]
pub(crate) struct Forgets {
    blocked: HashSet<String>,
    unfriended: HashSet<String>,
}

impl Forgets {
    /// Whisps and friend requests from this user stay hidden.
    pub(crate) fn hides_sender(&self, user_id: &str) -> bool {
        self.blocked.contains(user_id)
    }

    /// This user's friend row stays hidden.
    pub(crate) fn hides_friend(&self, user_id: &str) -> bool {
        self.blocked.contains(user_id) || self.unfriended.contains(user_id)
    }
}

/// Badge counts for tabs and the app icon.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, uniffi::Record)]
pub struct InboxCounts {
    /// Unread direct whisps (the inbox snapshot).
    pub direct_unread: u32,
    /// Unread group whisps across all groups (the groups snapshot).
    pub group_unread: u32,
    /// Pending incoming friend requests (the requests snapshot).
    pub friend_requests: u32,
}

#[uniffi::export]
impl WhispCore {
    /// Badge counts from the latest snapshots, without I/O. Zero for snapshots
    /// not loaded yet (`refresh_inbox`, `groups`, `friend_requests`).
    pub fn inbox_counts(&self) -> InboxCounts {
        self.counts()
    }

    /// Delivers the current counts immediately (if any snapshot was loaded),
    /// then every change.
    pub fn subscribe_inbox_counts(
        &self,
        listener: Box<dyn InboxCountsListener>,
    ) -> Arc<Subscription> {
        self.counts.subscribe(Arc::from(listener))
    }
}

impl WhispCore {
    /// Recomputes and publishes friend rows (if `friends.list` was loaded) and
    /// counts. Returns the rows (empty before the first load).
    pub(crate) fn publish_views(&self) -> Vec<Friend> {
        let rows = self
            .friend_rows
            .lock()
            .map(|rows| rows.clone())
            .unwrap_or_default();
        let friends = rows.map(|rows| {
            let inbox = self.inbox.latest().unwrap_or_default();
            let outbox = self.outbox.latest().unwrap_or_default();
            let sent_kinds = self
                .sent_kinds
                .lock()
                .map(|kinds| kinds.clone())
                .unwrap_or_default();
            let me = match self.session.latest() {
                Some(SessionState::SignedIn { account }) => Some(account.id),
                _ => None,
            };
            let friends = friend_rows(&rows, &inbox, &outbox, &sent_kinds, me.as_deref());
            self.friends.publish(friends.clone());
            friends
        });
        self.refresh_group_summary_kinds(&std::collections::HashMap::new());
        self.publish_counts();
        friends.unwrap_or_default()
    }

    pub(crate) fn publish_counts(&self) {
        if self.inbox.latest().is_some()
            || self.groups.latest().is_some()
            || self.friend_requests.latest().is_some()
        {
            self.counts.publish(self.counts());
        }
    }

    fn counts(&self) -> InboxCounts {
        let count = |n: usize| u32::try_from(n).unwrap_or(u32::MAX);
        InboxCounts {
            direct_unread: count(self.inbox.latest().map_or(0, |items| items.len())),
            group_unread: self.groups.latest().map_or(0, |groups| {
                groups
                    .iter()
                    .fold(0u32, |sum, group| sum.saturating_add(group.unread_count))
            }),
            friend_requests: count(self.friend_requests.latest().map_or(0, |r| r.len())),
        }
    }

    /// Clears derived state for an account switch (called with the epoch locked).
    pub(crate) fn reset_views(&self) {
        if let Ok(mut rows) = self.friend_rows.lock() {
            *rows = None;
        }
        if self.friends.latest().is_some() {
            self.friends.publish(Vec::new());
        }
        if self.friend_requests.latest().is_some() {
            self.friend_requests.publish(Vec::new());
        }
        if self.groups.latest().is_some() {
            self.groups.publish(Vec::new());
        }
        if self.counts.latest().is_some() {
            self.counts.publish(InboxCounts::default());
        }
    }

    /// Position in the forget log. Capture it before a fetch's request and
    /// filter its results with `forgotten_since` (under `in_account`).
    pub(crate) fn forget_mark(&self) -> Result<usize, CoreError> {
        Ok(self.forgotten.lock().map_err(|_| poisoned())?.len())
    }

    /// Users blocked or unfriended after `mark`.
    pub(crate) fn forgotten_since(&self, mark: usize) -> Result<Forgets, CoreError> {
        let forgotten = self.forgotten.lock().map_err(|_| poisoned())?;
        let mut forgets = Forgets::default();
        for entry in forgotten.get(mark..).unwrap_or_default() {
            match entry {
                Forgotten::Blocked(id) => forgets.blocked.insert(id.clone()),
                Forgotten::Unfriended(id) => forgets.unfriended.insert(id.clone()),
            };
        }
        Ok(forgets)
    }

    fn record_forgotten(&self, entry: Forgotten) -> Result<(), CoreError> {
        self.forgotten.lock().map_err(|_| poisoned())?.push(entry);
        Ok(())
    }

    /// Removes everything from `user_id` from the local snapshots (after a
    /// block), including from fetches already in flight. Run under `in_account`.
    pub(crate) fn forget_user(&self, user_id: &str) -> Result<(), CoreError> {
        self.record_forgotten(Forgotten::Blocked(user_id.into()))?;
        if let Some(items) = self.inbox.latest() {
            self.inbox.publish(
                items
                    .into_iter()
                    .filter(|item| item.sender_id != user_id)
                    .collect(),
            );
        }
        if let Ok(mut deliveries) = self.deliveries.lock() {
            deliveries.retain(|_, delivery| delivery.sender_id != user_id);
        }
        self.forget_replay_sender(user_id);
        self.forget_group_sender(user_id)?;
        if let Some(requests) = self.friend_requests.latest() {
            self.friend_requests.publish(
                requests
                    .into_iter()
                    .filter(|request| request.from_user_id != user_id)
                    .collect(),
            );
        }
        self.forget_friend_rows(user_id)
    }

    /// Drops a removed friend's row, including from fetches already in
    /// flight. Run under `in_account`.
    pub(crate) fn forget_friend(&self, friend_id: &str) -> Result<(), CoreError> {
        self.record_forgotten(Forgotten::Unfriended(friend_id.into()))?;
        self.forget_replay_sender(friend_id);
        self.forget_friend_rows(friend_id)
    }

    /// Marks the latest received whisp from `sender_id` as replayed in the
    /// local friend rows and republishes immediately. Run under `in_account`.
    pub(crate) fn mark_received_replayed(&self, sender_id: &str) {
        if let Ok(mut rows) = self.friend_rows.lock()
            && let Some(rows) = rows.as_mut()
            && let Some(row) = rows.iter_mut().find(|row| row.id == sender_id)
        {
            row.last_received_replayed = Some(true);
        }
        self.publish_views();
    }
}

fn poisoned() -> CoreError {
    CoreError::storage(
        "forgotten users",
        "the in-memory forgotten users are poisoned",
    )
}

/// `useFriendRows`: one row per friend in server order.
pub(crate) fn friend_rows(
    rows: &[FriendRow],
    inbox: &[InboxItem],
    outbox: &[OutboxItem],
    sent_kinds: &SentKinds,
    me: Option<&str>,
) -> Vec<Friend> {
    let mut unread: HashMap<&str, Vec<&InboxItem>> = HashMap::new();
    for item in inbox.iter().filter(|item| item.group_id.is_none()) {
        unread
            .entry(item.sender_id.as_str())
            .or_default()
            .push(item);
    }
    // The newest direct job per recipient decides the outbox override.
    let mut latest_job: HashMap<&str, &OutboxItem> = HashMap::new();
    for job in outbox.iter().filter(|job| job.group_id.is_none()) {
        for recipient in &job.recipient_ids {
            let slot = latest_job.entry(recipient.as_str()).or_insert(job);
            if job.created_at > slot.created_at {
                *slot = job;
            }
        }
    }
    rows.iter()
        .map(|row| {
            let mut friend = row.base();
            let messages = unread.get(row.id.as_str()).map_or(&[][..], Vec::as_slice);
            friend.unread_count = u32::try_from(messages.len()).unwrap_or(u32::MAX);
            friend.activity = activity(
                row,
                messages,
                latest_job.get(row.id.as_str()).copied(),
                outbox,
                sent_kinds,
                me == Some(row.id.as_str()),
            );
            friend
        })
        .collect()
}

fn activity(
    row: &FriendRow,
    unread: &[&InboxItem],
    job: Option<&OutboxItem>,
    outbox: &[OutboxItem],
    sent_kinds: &SentKinds,
    is_self: bool,
) -> Option<FriendActivity> {
    if let Some(job) = job {
        let pending = match &job.status {
            OutboxStatus::Sending {
                last_error: None, ..
            } => Some(PendingSendState::Uploading),
            OutboxStatus::Sending {
                last_error: Some(_),
                ..
            } => Some(PendingSendState::Retrying),
            OutboxStatus::Blocked { .. } => Some(PendingSendState::Blocked),
            OutboxStatus::Sent | OutboxStatus::Failed { .. } => None,
        };
        if let Some(state) = pending {
            return Some(FriendActivity::Sending {
                media_kind: job.media_kind,
                state,
            });
        }
        if let OutboxStatus::Failed { failure, .. } = job.status {
            return Some(FriendActivity::SendFailed {
                media_kind: job.media_kind,
                failure,
            });
        }
        // A sent whisp that skipped this friend (they cannot receive encrypted
        // whisps yet) failed for them, like the Expo app's partial delivery.
        if job.recipients.iter().any(|recipient| {
            recipient.user_id == row.id && recipient.status == RecipientStatus::Skipped
        }) {
            return Some(FriendActivity::SendFailed {
                media_kind: job.media_kind,
                failure: FailureReason::RecipientUpdateRequired,
            });
        }
    }
    // Sending to yourself shows the server state, never "sent" from the outbox.
    let sent_job = job.filter(|job| !is_self && job.status == OutboxStatus::Sent);
    let incoming = unread.iter().max_by_key(|item| item.received_at);
    let incoming_ms = incoming.map_or(0, |item| ms(item.received_at));
    let outgoing_ms = row.last_activity_timestamp.unwrap_or(0);
    let partner_ms = row.partner_last_activity_timestamp.unwrap_or(0);
    let outbox_ms = sent_job.map_or(0, |job| ms(job.created_at));
    let effective_outgoing = outgoing_ms.max(outbox_ms);
    let latest = incoming_ms.max(partner_ms).max(effective_outgoing);
    if latest <= 0 {
        return None;
    }
    let at = crate::timestamp::system_time(latest);
    let last_mime_kind = row
        .receipt_kind
        .or_else(|| crate::inbox::media_kind(row.last_mime_type.as_deref()));
    if effective_outgoing > 0 && effective_outgoing == latest {
        let media_kind = match sent_job {
            Some(job) if outbox_ms >= outgoing_ms => Some(job.media_kind),
            _ => row.last_message_id.as_deref().and_then(|id| {
                outbox
                    .iter()
                    .find(|job| job.job_id == id)
                    .map(|job| job.media_kind)
                    .or_else(|| sent_kinds.kind(id))
            }),
        }
        .or(last_mime_kind);
        // None of their devices can open the server's last whisp yet (a newer
        // send from this device outranks it). Rows don't show the media kind
        // of these states; a kind this device never saw reads as a photo.
        if !is_self && outgoing_ms >= outbox_ms {
            let kind = media_kind.unwrap_or(MediaKind::Photo);
            match row.last_sent_delivery {
                Some(SentDelivery::Waiting) => {
                    return Some(FriendActivity::Sending {
                        media_kind: kind,
                        state: PendingSendState::Delivering,
                    });
                }
                Some(SentDelivery::Undeliverable) => {
                    return Some(FriendActivity::SendFailed {
                        media_kind: kind,
                        failure: FailureReason::NotDelivered,
                    });
                }
                None => {}
            }
        }
        return Some(FriendActivity::Sent {
            media_kind,
            at,
            opened: is_self || (row.last_sent_opened == Some(true) && outgoing_ms >= outbox_ms),
            replayed: !is_self && row.last_sent_replayed == Some(true) && outgoing_ms >= outbox_ms,
        });
    }
    if let Some(item) = incoming.filter(|_| incoming_ms == latest) {
        return Some(FriendActivity::Received {
            media_kind: item.media_kind,
            at,
            unread: true,
            replayed: false,
        });
    }
    Some(FriendActivity::Received {
        media_kind: last_mime_kind,
        at,
        unread: false,
        replayed: row.last_received_replayed == Some(true),
    })
}

fn ms(time: SystemTime) -> i64 {
    i64::try_from(crate::session::unix_ms(time)).unwrap_or(i64::MAX)
}

#[cfg(test)]
#[path = "views_tests.rs"]
mod tests;
