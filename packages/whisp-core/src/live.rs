//! Foreground live updates. The server sends pushes, but a foreground app
//! must not depend on them (push off, denied, late, or absent as on a local
//! stack), so while the app holds `start_live_updates`'s subscription the
//! core polls the lists push would refresh. The removed Expo app did the
//! same by polling while Friends was visible (`apps/expo/src/app/friends.tsx`
//! in git history).
use crate::{SessionState, Subscription, WhispCore, inbox::KindSync};
use std::{sync::Arc, time::Duration};
use tokio::{
    sync::oneshot,
    time::{Instant, MissedTickBehavior},
};

/// How often a foreground app polls: four queries per poll, plus one MLS sync
/// per conversation with a newly listed whisp whose media kind is not yet
/// verified, well under the server's 60 requests per 10 seconds per user.
const LIVE_INTERVAL: Duration = Duration::from_secs(5);

#[uniffi::export(async_runtime = "tokio")]
impl WhispCore {
    /// Keeps the inbox (direct and group whisps, with friend rows), friend
    /// requests, and groups current while the returned `Subscription` is
    /// held, by refreshing them every 5 seconds and publishing through the
    /// usual listeners. Hold one while the app is in the foreground (from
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

    async fn poll(&self) {
        if !matches!(self.session.latest(), Some(SessionState::SignedIn { .. })) {
            return;
        }
        // Each result is already published to listeners. A failure leaves
        // the last snapshot in place for the next poll to replace, and a
        // revoked session signs out inside `authorized`, ending the polls.
        let _ = tokio::join!(
            self.refresh_inbox_syncing(KindSync::Untried),
            self.friend_requests(),
            self.groups()
        );
    }
}

#[cfg(test)]
#[path = "live_tests.rs"]
mod tests;
