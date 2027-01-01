//! Push-based state for native view models. Each channel keeps its latest
//! value, replays it to new subscribers, and fans out every change.
use crate::{
    Friend, FriendRequest, GroupSummary, InboxCounts, InboxItem, OutboxItem, ReplayableFriend,
    SessionState,
};
use std::sync::{Arc, Mutex, Weak};

/// Receives `SessionState` changes. Called on a Rust-owned thread; hop to the
/// main actor / main dispatcher before touching UI state.
#[uniffi::export(callback_interface)]
pub trait SessionListener: Send + Sync {
    fn on_session_changed(&self, state: SessionState);
}

/// Receives full outbox snapshots (oldest first) whenever any job changes.
#[uniffi::export(callback_interface)]
pub trait OutboxListener: Send + Sync {
    fn on_outbox_changed(&self, items: Vec<OutboxItem>);
}

/// Receives full inbox snapshots whenever the unread set changes.
#[uniffi::export(callback_interface)]
pub trait InboxListener: Send + Sync {
    fn on_inbox_changed(&self, items: Vec<InboxItem>);
}

/// Receives one group's unread whisps (newest first) whenever they change:
/// after `group_inbox`, after `refresh_inbox` (pushes and foreground
/// refreshes), when a whisp is acknowledged, a sender is blocked, or you
/// leave the group.
#[uniffi::export(callback_interface)]
pub trait GroupInboxListener: Send + Sync {
    fn on_group_inbox_changed(&self, items: Vec<InboxItem>);
}

/// Receives the friends list (server order) whenever friends, the inbox, or
/// the outbox change, because each `Friend` row combines all three.
#[uniffi::export(callback_interface)]
pub trait FriendsListener: Send + Sync {
    fn on_friends_changed(&self, friends: Vec<Friend>);
}

/// Receives pending incoming friend requests whenever they change.
#[uniffi::export(callback_interface)]
pub trait FriendRequestsListener: Send + Sync {
    fn on_friend_requests_changed(&self, requests: Vec<FriendRequest>);
}

/// Receives the groups list whenever it changes.
#[uniffi::export(callback_interface)]
pub trait GroupsListener: Send + Sync {
    fn on_groups_changed(&self, groups: Vec<GroupSummary>);
}

/// Receives badge counts whenever the inbox, groups, or friend requests change.
#[uniffi::export(callback_interface)]
pub trait InboxCountsListener: Send + Sync {
    fn on_inbox_counts_changed(&self, counts: InboxCounts);
}

/// Receives friends with active 2-minute replay batches whenever they change.
#[uniffi::export(callback_interface)]
pub trait ReplaysListener: Send + Sync {
    fn on_replays_changed(&self, items: Vec<ReplayableFriend>);
}

/// Keeps a listener registered. Call `cancel()` (Kotlin: also `close()`), or
/// release the last reference (Swift `deinit`), to stop delivery.
#[derive(uniffi::Object)]
pub struct Subscription {
    cancel: Mutex<Option<Box<dyn FnOnce() + Send>>>,
}

#[uniffi::export]
impl Subscription {
    /// Stops delivery. Idempotent. A callback already in flight may still arrive.
    pub fn cancel(&self) {
        let cancel = self.cancel.lock().ok().and_then(|mut slot| slot.take());
        if let Some(cancel) = cancel {
            cancel();
        }
    }
}

impl Subscription {
    /// A subscription that runs `cancel` once, on `cancel()` or drop.
    pub(crate) fn new(cancel: impl FnOnce() + Send + 'static) -> Arc<Self> {
        Arc::new(Self {
            cancel: Mutex::new(Some(Box::new(cancel))),
        })
    }
}

impl Drop for Subscription {
    fn drop(&mut self) {
        self.cancel();
    }
}

/// Delivers every channel's notifications for one core, one at a time, in
/// publication order, and never while the publisher holds a lock.
///
/// A listener may re-enter the core synchronously: Kotlin's `trySend` resumes
/// a `Dispatchers.Main.immediate` collector inline on the main thread. So no
/// foreign callback may run under a non-reentrant lock such as the account
/// epoch (`WhispCore::in_account`), which holds delivery back with `defer`
/// until it unlocks. Publications are queued in the order they update their
/// channel, and whichever thread finds the queue idle delivers it, so a reset
/// published after a result is always delivered after it, and a notification
/// published from inside a callback is delivered once that callback returns.
#[derive(Default)]
pub(crate) struct Deliveries {
    queue: Mutex<DeliveryQueue>,
}

#[derive(Default)]
struct DeliveryQueue {
    pending: std::collections::VecDeque<Box<dyn FnOnce() + Send>>,
    draining: bool,
    holds: usize,
}

impl Deliveries {
    pub(crate) fn new() -> Arc<Self> {
        Arc::default()
    }

    fn push(&self, delivery: Box<dyn FnOnce() + Send>) {
        self.lock().pending.push_back(delivery);
    }

    /// Hold this core's queue across threads until the last guard drops.
    pub(crate) fn defer(&self) -> Deferred<'_> {
        self.lock().holds += 1;
        Deferred { deliveries: self }
    }

    fn drain(&self) {
        // A panicking listener must not stop every later delivery.
        struct Draining<'a>(Option<&'a Deliveries>);
        impl Drop for Draining<'_> {
            fn drop(&mut self) {
                if let Some(deliveries) = self.0 {
                    deliveries.lock().draining = false;
                }
            }
        }
        let mut queue = self.lock();
        if queue.draining || queue.holds != 0 {
            return;
        }
        queue.draining = true;
        let mut draining = Draining(Some(self));
        while queue.holds == 0 {
            let Some(delivery) = queue.pending.pop_front() else {
                break;
            };
            drop(queue);
            delivery();
            queue = self.lock();
        }
        // Release ownership while still holding the lock that observed the
        // empty or paused queue, so a concurrent publisher cannot miss its turn.
        queue.draining = false;
        draining.0 = None;
    }

    fn lock(&self) -> std::sync::MutexGuard<'_, DeliveryQueue> {
        self.queue
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner)
    }
}

/// See `Deliveries::defer`.
pub(crate) struct Deferred<'a> {
    deliveries: &'a Deliveries,
}

impl Drop for Deferred<'_> {
    fn drop(&mut self) {
        self.deliveries.lock().holds -= 1;
        self.deliveries.drain();
    }
}

/// One observable value with its subscribers.
pub(crate) struct Channel<V: Clone + PartialEq + Send + 'static, L: ?Sized + Send + Sync + 'static>
{
    state: Mutex<ChannelState<V, L>>,
    deliver: fn(&L, V),
    deliveries: Arc<Deliveries>,
}

struct ChannelState<V, L: ?Sized> {
    latest: Option<V>,
    next_id: u64,
    listeners: Vec<(u64, Arc<L>)>,
}

impl<V: Clone + PartialEq + Send + 'static, L: ?Sized + Send + Sync + 'static> Channel<V, L> {
    pub(crate) fn new(
        initial: Option<V>,
        deliver: fn(&L, V),
        deliveries: &Arc<Deliveries>,
    ) -> Arc<Self> {
        Arc::new(Self {
            state: Mutex::new(ChannelState {
                latest: initial,
                next_id: 0,
                listeners: Vec::new(),
            }),
            deliver,
            deliveries: Arc::clone(deliveries),
        })
    }

    /// Registers `listener` and, if a value exists, delivers it (before
    /// returning unless deliveries are already running or held back; see
    /// `Deliveries`).
    pub(crate) fn subscribe(self: &Arc<Self>, listener: Arc<L>) -> Arc<Subscription> {
        let id = {
            let mut state = self.lock();
            let id = state.next_id;
            state.next_id += 1;
            state.listeners.push((id, Arc::clone(&listener)));
            if let Some(value) = state.latest.clone() {
                let deliver = self.deliver;
                self.deliveries
                    .push(Box::new(move || deliver(&listener, value)));
            }
            id
        };
        self.deliveries.drain();
        let channel: Weak<Self> = Arc::downgrade(self);
        Subscription::new(move || {
            if let Some(channel) = channel.upgrade() {
                channel.lock().listeners.retain(|(other, _)| *other != id);
            }
        })
    }

    /// Stores `value` and notifies every listener if it differs from the latest.
    pub(crate) fn publish(&self, value: V) {
        {
            let mut state = self.lock();
            if state.latest.as_ref() == Some(&value) {
                return;
            }
            state.latest = Some(value.clone());
            let listeners: Vec<Arc<L>> = state
                .listeners
                .iter()
                .map(|(_, listener)| Arc::clone(listener))
                .collect();
            if !listeners.is_empty() {
                let deliver = self.deliver;
                // Queued under the channel lock: delivery order is update order.
                self.deliveries.push(Box::new(move || {
                    for listener in listeners {
                        deliver(&listener, value.clone());
                    }
                }));
            }
        }
        self.deliveries.drain();
    }

    pub(crate) fn latest(&self) -> Option<V> {
        self.lock().latest.clone()
    }

    fn lock(&self) -> std::sync::MutexGuard<'_, ChannelState<V, L>> {
        // A panicking listener must not wedge every later subscription.
        self.state
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner)
    }
}

pub(crate) type SessionChannel = Channel<SessionState, dyn SessionListener>;
pub(crate) type OutboxChannel = Channel<Vec<OutboxItem>, dyn OutboxListener>;
pub(crate) type InboxChannel = Channel<Vec<InboxItem>, dyn InboxListener>;
pub(crate) type GroupInboxChannel = Channel<Vec<InboxItem>, dyn GroupInboxListener>;

pub(crate) type FriendsChannel = Channel<Vec<Friend>, dyn FriendsListener>;
pub(crate) type FriendRequestsChannel = Channel<Vec<FriendRequest>, dyn FriendRequestsListener>;
pub(crate) type GroupsChannel = Channel<Vec<GroupSummary>, dyn GroupsListener>;
pub(crate) type CountsChannel = Channel<InboxCounts, dyn InboxCountsListener>;
pub(crate) type ReplaysChannel = Channel<Vec<ReplayableFriend>, dyn ReplaysListener>;

pub(crate) fn replays_channel(deliveries: &Arc<Deliveries>) -> Arc<ReplaysChannel> {
    Channel::new(Some(Vec::new()), |l, v| l.on_replays_changed(v), deliveries)
}

pub(crate) fn friends_channel(deliveries: &Arc<Deliveries>) -> Arc<FriendsChannel> {
    Channel::new(None, |l, v| l.on_friends_changed(v), deliveries)
}

pub(crate) fn friend_requests_channel(deliveries: &Arc<Deliveries>) -> Arc<FriendRequestsChannel> {
    Channel::new(None, |l, v| l.on_friend_requests_changed(v), deliveries)
}

pub(crate) fn groups_channel(deliveries: &Arc<Deliveries>) -> Arc<GroupsChannel> {
    Channel::new(None, |l, v| l.on_groups_changed(v), deliveries)
}

pub(crate) fn counts_channel(deliveries: &Arc<Deliveries>) -> Arc<CountsChannel> {
    Channel::new(None, |l, v| l.on_inbox_counts_changed(v), deliveries)
}

pub(crate) fn session_channel(deliveries: &Arc<Deliveries>) -> Arc<SessionChannel> {
    Channel::new(
        Some(SessionState::Unknown),
        |l, v| l.on_session_changed(v),
        deliveries,
    )
}

pub(crate) fn outbox_channel(deliveries: &Arc<Deliveries>) -> Arc<OutboxChannel> {
    Channel::new(None, |l, v| l.on_outbox_changed(v), deliveries)
}

pub(crate) fn inbox_channel(deliveries: &Arc<Deliveries>) -> Arc<InboxChannel> {
    Channel::new(None, |l, v| l.on_inbox_changed(v), deliveries)
}

pub(crate) fn group_inbox_channel(deliveries: &Arc<Deliveries>) -> Arc<GroupInboxChannel> {
    Channel::new(None, |l, v| l.on_group_inbox_changed(v), deliveries)
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;

    #[derive(Default)]
    pub(crate) struct Recorder(pub Mutex<Vec<SessionState>>);
    impl SessionListener for Arc<Recorder> {
        fn on_session_changed(&self, state: SessionState) {
            self.0.lock().expect("recorder").push(state);
        }
    }
    impl Recorder {
        pub(crate) fn seen(&self) -> Vec<SessionState> {
            self.0.lock().expect("recorder").clone()
        }
    }

    #[test]
    fn another_thread_cannot_flush_deferred_publications() {
        let deliveries = Deliveries::new();
        let channel = session_channel(&deliveries);
        let recorder = Arc::new(Recorder::default());
        let _subscription = channel.subscribe(Arc::new(Arc::clone(&recorder)));
        let hold = deliveries.defer();
        channel.publish(SessionState::SignedOut);
        std::thread::scope(|scope| {
            scope.spawn(|| deliveries.drain());
        });
        assert_eq!(recorder.seen(), [SessionState::Unknown]);
        drop(hold);
        assert_eq!(
            recorder.seen(),
            [SessionState::Unknown, SessionState::SignedOut]
        );
    }

    #[test]
    fn replays_latest_then_publishes_only_changes() {
        let channel = session_channel(&Deliveries::new());
        let recorder = Arc::new(Recorder::default());
        let _subscription = channel.subscribe(Arc::new(Arc::clone(&recorder)));
        channel.publish(SessionState::SignedOut);
        channel.publish(SessionState::SignedOut);
        assert_eq!(
            recorder.seen(),
            [SessionState::Unknown, SessionState::SignedOut]
        );
    }

    #[test]
    fn cancel_and_drop_stop_delivery() {
        let channel = session_channel(&Deliveries::new());
        let cancelled = Arc::new(Recorder::default());
        let dropped = Arc::new(Recorder::default());
        let subscription = channel.subscribe(Arc::new(Arc::clone(&cancelled)));
        subscription.cancel();
        subscription.cancel();
        drop(channel.subscribe(Arc::new(Arc::clone(&dropped))));
        channel.publish(SessionState::SignedOut);
        assert_eq!(cancelled.seen(), [SessionState::Unknown]);
        assert_eq!(dropped.seen(), [SessionState::Unknown]);
    }

    #[test]
    fn channels_without_a_value_do_not_replay() {
        struct Count(Mutex<usize>);
        impl OutboxListener for Count {
            fn on_outbox_changed(&self, _: Vec<OutboxItem>) {
                *self.0.lock().expect("count") += 1;
            }
        }
        let channel = outbox_channel(&Deliveries::new());
        let count = Arc::new(Count(Mutex::new(0)));
        let listener: Arc<dyn OutboxListener> = count.clone();
        let _subscription = channel.subscribe(listener);
        assert_eq!(*count.0.lock().expect("count"), 0);
        channel.publish(Vec::new());
        assert_eq!(*count.0.lock().expect("count"), 1);
        assert_eq!(channel.latest(), Some(Vec::new()));
    }
}
