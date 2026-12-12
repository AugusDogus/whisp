//! Push-based state for native view models. Each channel keeps its latest
//! value, replays it to new subscribers, and fans out every change.
use crate::{
    Friend, FriendRequest, GroupSummary, InboxCounts, InboxItem, OutboxItem, SessionState,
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

/// One observable value with its subscribers.
pub(crate) struct Channel<V: Clone + PartialEq + Send + 'static, L: ?Sized + Send + Sync + 'static>
{
    state: Mutex<ChannelState<V, L>>,
    deliver: fn(&L, V),
}

struct ChannelState<V, L: ?Sized> {
    latest: Option<V>,
    next_id: u64,
    listeners: Vec<(u64, Arc<L>)>,
}

impl<V: Clone + PartialEq + Send + 'static, L: ?Sized + Send + Sync + 'static> Channel<V, L> {
    pub(crate) fn new(initial: Option<V>, deliver: fn(&L, V)) -> Arc<Self> {
        Arc::new(Self {
            state: Mutex::new(ChannelState {
                latest: initial,
                next_id: 0,
                listeners: Vec::new(),
            }),
            deliver,
        })
    }

    /// Registers `listener` and, if a value exists, delivers it synchronously
    /// before returning.
    pub(crate) fn subscribe(self: &Arc<Self>, listener: Arc<L>) -> Arc<Subscription> {
        let (id, replay) = {
            let mut state = self.lock();
            let id = state.next_id;
            state.next_id += 1;
            state.listeners.push((id, Arc::clone(&listener)));
            (id, state.latest.clone())
        };
        // Never call foreign code while holding the lock: a listener may
        // re-enter the core (for example to read `session_state`).
        if let Some(value) = replay {
            (self.deliver)(&listener, value);
        }
        let channel: Weak<Self> = Arc::downgrade(self);
        Subscription::new(move || {
            if let Some(channel) = channel.upgrade() {
                channel.lock().listeners.retain(|(other, _)| *other != id);
            }
        })
    }

    /// Stores `value` and notifies every listener if it differs from the latest.
    pub(crate) fn publish(&self, value: V) {
        let listeners = {
            let mut state = self.lock();
            if state.latest.as_ref() == Some(&value) {
                return;
            }
            state.latest = Some(value.clone());
            state
                .listeners
                .iter()
                .map(|(_, listener)| Arc::clone(listener))
                .collect::<Vec<_>>()
        };
        for listener in listeners {
            (self.deliver)(&listener, value.clone());
        }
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

pub(crate) fn friends_channel() -> Arc<FriendsChannel> {
    Channel::new(None, |l, v| l.on_friends_changed(v))
}

pub(crate) fn friend_requests_channel() -> Arc<FriendRequestsChannel> {
    Channel::new(None, |l, v| l.on_friend_requests_changed(v))
}

pub(crate) fn groups_channel() -> Arc<GroupsChannel> {
    Channel::new(None, |l, v| l.on_groups_changed(v))
}

pub(crate) fn counts_channel() -> Arc<CountsChannel> {
    Channel::new(None, |l, v| l.on_inbox_counts_changed(v))
}

pub(crate) fn session_channel() -> Arc<SessionChannel> {
    Channel::new(Some(SessionState::Unknown), |l, v| l.on_session_changed(v))
}

pub(crate) fn outbox_channel() -> Arc<OutboxChannel> {
    Channel::new(None, |l, v| l.on_outbox_changed(v))
}

pub(crate) fn inbox_channel() -> Arc<InboxChannel> {
    Channel::new(None, |l, v| l.on_inbox_changed(v))
}

pub(crate) fn group_inbox_channel() -> Arc<GroupInboxChannel> {
    Channel::new(None, |l, v| l.on_group_inbox_changed(v))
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
    fn replays_latest_then_publishes_only_changes() {
        let channel = session_channel();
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
        let channel = session_channel();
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
        let channel = outbox_channel();
        let count = Arc::new(Count(Mutex::new(0)));
        let listener: Arc<dyn OutboxListener> = count.clone();
        let _subscription = channel.subscribe(listener);
        assert_eq!(*count.0.lock().expect("count"), 0);
        channel.publish(Vec::new());
        assert_eq!(*count.0.lock().expect("count"), 1);
        assert_eq!(channel.latest(), Some(Vec::new()));
    }
}
