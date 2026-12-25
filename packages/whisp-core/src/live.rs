//! Foreground live updates. The server sends pushes, but a foreground app
//! must not depend on them (push off, denied, late, or absent as on a local
//! stack), so while the app holds `start_live_updates`'s subscription the
//! core polls the lists push would refresh. The removed Expo app did the
//! same by polling while Friends was visible (`apps/expo/src/app/friends.tsx`
//! in git history).
use crate::{CoreError, SessionState, Subscription, WhispCore, inbox::KindSync};
use serde_json::Value;
use std::{
    sync::{Arc, atomic::Ordering},
    time::Duration,
};
use tokio::{
    sync::oneshot,
    time::{Instant, MissedTickBehavior},
};

/// How often a foreground app polls: one query while nothing changed, else
/// five, plus one MLS sync per conversation with a newly listed whisp whose
/// media kind is not yet verified, well under the server's 60 requests per 10
/// seconds per user.
const LIVE_INTERVAL: Duration = Duration::from_secs(5);

/// How long an unchanged list version is trusted. It does not cover every
/// input of the lists (friends' names, avatars and devices, suspensions).
const FULL_REFRESH: Duration = Duration::from_secs(60);

/// The list updates one complete poll makes: inbox with friends, requests,
/// and groups.
const POLL_UPDATES: u64 = 3;

/// The lists as the last poll that loaded them left them.
pub(crate) struct Listed {
    epoch: u64,
    /// `messages.listVersion`, read before the lists. `None` when that poll
    /// cannot vouch for them, so the next one loads them again.
    version: Option<String>,
    /// This install's device, which decides what the lists leave out.
    device: Option<Value>,
    /// `WhispCore::list_updates` once the poll had published its lists.
    updates: u64,
    since: Instant,
}

#[whisp_core_macros::export]
impl WhispCore {
    /// Keeps the inbox (direct and group whisps, with friend rows), friend
    /// requests, and groups current while the returned `Subscription` is
    /// held, by checking every 5 seconds whether they changed, refreshing them
    /// if so (and every minute regardless), and publishing through the usual
    /// listeners. Hold one while the app is in the foreground (from
    /// scene activation / `onStart`) and cancel it when the app backgrounds.
    ///
    /// The first poll runs one interval after the call, since activation
    /// refreshes anyway. Polls run only while signed in and never overlap.
    /// A failed poll (offline, server error) changes nothing and the next
    /// one retries; pull to refresh is where failures are shown. Cancelling
    /// lets a poll already running finish.
    pub async fn start_live_updates(self: Arc<Self>) -> Arc<Subscription> {
        self.live_updates_every(LIVE_INTERVAL)
    }
}

impl WhispCore {
    /// `start_live_updates` with any interval. Must run inside the Tokio runtime.
    pub(crate) fn live_updates_every(self: Arc<Self>, interval: Duration) -> Arc<Subscription> {
        let (stop, mut stopped) = oneshot::channel::<()>();
        // Weak, so a forgotten subscription never keeps the core alive.
        let core = Arc::downgrade(&self);
        tokio::spawn(async move {
            let mut ticks = tokio::time::interval_at(Instant::now() + interval, interval);
            ticks.set_missed_tick_behavior(MissedTickBehavior::Delay);
            loop {
                // A poll is never interrupted mid-request: stopping is only
                // observed between polls.
                tokio::select! {
                    _ = &mut stopped => return,
                    _ = ticks.tick() => {}
                }
                let Some(core) = core.upgrade() else { return };
                core.poll().await;
            }
        });
        Subscription::new(move || drop(stop))
    }

    pub(crate) async fn poll(&self) {
        if !matches!(self.session.latest(), Some(SessionState::SignedIn { .. })) {
            return;
        }
        let epoch = self.account_epoch();
        let since = Instant::now();
        let Ok(session) = self.active_session().await else {
            return;
        };
        let device = self.device_input(&session).await;
        // Read before the lists: a change made while they load moves the
        // version past this one, so the next poll loads them again.
        let version = self
            .api
            .query::<Option<String>>(&session.cookie, "messages.listVersion", None)
            .await;
        let version = self.authorized(&session, version).await;
        // A view receipt that is still pending is sent by the inbox refresh.
        let due = self.refresh_due(epoch)
            || !self
                .pending_receipts(&session)
                .await
                .is_ok_and(|pending| pending.is_empty());
        let version = match version {
            Ok(version) => version,
            Err(CoreError::Unauthorized | CoreError::AccountChanged { .. }) => return,
            // Probably offline, where the lists would fail too: try them only
            // when they are due, not on every poll.
            Err(CoreError::Network { .. }) if !due => return,
            // Servers without the procedure (404): always load the lists.
            Err(_) => None,
        };
        if !due
            && version
                .as_deref()
                .is_some_and(|version| self.lists_current(version, device.as_ref()))
        {
            return;
        }
        let updates = self.list_updates.load(Ordering::SeqCst);
        // Each result is already published to listeners. A failure leaves
        // the last snapshot in place for the next poll to replace, and a
        // revoked session signs out inside `authorized`, ending the polls.
        let (inbox, requests, groups) = tokio::join!(
            self.refresh_inbox_syncing(KindSync::Untried),
            self.friend_requests(),
            self.groups()
        );
        let complete = inbox.is_ok() && requests.is_ok() && groups.is_ok();
        // Any other update during this poll may have published rows older
        // than `version`, or made a refresh above drop its own.
        let updates = updates + POLL_UPDATES;
        let version =
            version.filter(|_| complete && self.list_updates.load(Ordering::SeqCst) == updates);
        if let Ok(mut current) = self.listed.lock() {
            *current = Some(Listed {
                epoch,
                version,
                device,
                updates,
                since,
            });
        }
    }

    /// Whether no poll of this sign-in tried to load the lists for a minute.
    fn refresh_due(&self, epoch: u64) -> bool {
        !self.listed.lock().is_ok_and(|listed| {
            listed.as_ref().is_some_and(|listed| {
                listed.epoch == epoch && listed.since.elapsed() < FULL_REFRESH
            })
        })
    }

    /// Whether the published lists are still those a complete poll loaded for
    /// `version`.
    fn lists_current(&self, version: &str, device: Option<&Value>) -> bool {
        self.listed.lock().is_ok_and(|listed| {
            listed.as_ref().is_some_and(|listed| {
                listed.version.as_deref() == Some(version)
                    && listed.device.as_ref() == device
                    && listed.updates == self.list_updates.load(Ordering::SeqCst)
            })
        })
    }

    /// Records that published lists changed, or that a refresh left something
    /// out that the next one should retry, so the next poll loads every list.
    pub(crate) fn lists_updated(&self) {
        self.list_updates.fetch_add(1, Ordering::SeqCst);
    }
}

#[cfg(test)]
#[path = "live_tests.rs"]
mod tests;
