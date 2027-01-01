//! Memory only. A marker can be reused only for an authorized reference to
//! the same delivery, device, peer and direction. Never cache failed opens.
use crate::{FriendHistoryPage, MediaKind};
use std::{
    collections::{HashMap, HashSet, VecDeque},
    time::{Duration, Instant, SystemTime},
};

const HISTORY_WINDOW: Duration = Duration::from_secs(90 * 86400);
const PAGE_TTL: Duration = Duration::from_secs(120);
const PAGE_LIMIT: usize = 8;
const MARKER_LIMIT: usize = 2048;

struct Verified {
    friend: String,
    device: String,
    outgoing: bool,
    kind: MediaKind,
}

#[derive(Default)]
pub(crate) struct HistoryCache {
    recent: VecDeque<(String, Instant, FriendHistoryPage)>,
    verified: HashMap<String, Verified>,
}

impl HistoryCache {
    pub(crate) fn has_markers(&self) -> bool {
        !self.verified.is_empty()
    }

    pub(crate) fn forget(&mut self, friend: &str) {
        self.recent.retain(|(id, _, _)| id != friend);
        self.verified.retain(|_, item| item.friend != friend);
    }

    pub(crate) fn retain_friends(&mut self, friends: &HashSet<&str>) {
        self.recent
            .retain(|(id, _, _)| friends.contains(id.as_str()));
        self.verified
            .retain(|_, item| friends.contains(item.friend.as_str()));
    }

    pub(crate) fn kind(
        &self,
        device: &str,
        friend: &str,
        id: &str,
        outgoing: bool,
    ) -> Option<MediaKind> {
        let item = self.verified.get(id)?;
        (item.device == device && item.friend == friend && item.outgoing == outgoing)
            .then_some(item.kind)
    }

    pub(crate) fn remember(
        &mut self,
        device: &str,
        friend: &str,
        id: &str,
        outgoing: bool,
        kind: MediaKind,
    ) {
        if self.verified.len() >= MARKER_LIMIT {
            self.verified.clear();
        }
        self.verified.insert(
            id.into(),
            Verified {
                friend: friend.into(),
                device: device.into(),
                outgoing,
                kind,
            },
        );
        if let Some((_, _, page)) = self.recent.iter_mut().find(|(peer, _, _)| peer == friend)
            && let Some(entry) = page
                .entries
                .iter_mut()
                .find(|e| e.id == id && e.sent_by_me == outgoing && e.marker_pending)
        {
            entry.media_kind = Some(kind);
            entry.marker_pending = false;
        }
    }

    pub(crate) fn put(&mut self, friend: String, page: FriendHistoryPage) {
        self.recent.retain(|(id, _, _)| id != &friend);
        self.recent.push_front((friend, Instant::now(), page));
        self.recent.truncate(PAGE_LIMIT);
    }

    pub(crate) fn get(&self, friend: &str) -> Option<FriendHistoryPage> {
        let (_, _, page) = self
            .recent
            .iter()
            .find(|(id, time, _)| id == friend && time.elapsed() < PAGE_TTL)?;
        let mut page = page.clone();
        let cutoff = SystemTime::now() - HISTORY_WINDOW;
        page.entries.retain(|entry| entry.sent_at >= cutoff);
        Some(page)
    }
}

impl FriendHistoryPage {
    /// The newest page is authoritative. Join only at an exact overlap so a
    /// long suspension or a new friendship can't leave gaps or resurrect rows.
    pub(crate) fn refresh(
        mut self,
        mut previous: Self,
        changes: HashMap<String, (SystemTime, Option<SystemTime>)>,
    ) -> Self {
        if self.next_cursor.is_none() || changes.len() > 500 {
            return self;
        }
        let Some(last) = self.entries.last() else {
            return self;
        };
        let Some(index) = previous
            .entries
            .iter()
            .position(|entry| entry.id == last.id)
        else {
            return self;
        };
        let cutoff = self
            .observed_at
            .unwrap_or_else(SystemTime::now)
            .checked_sub(HISTORY_WINDOW)
            .unwrap_or(SystemTime::UNIX_EPOCH);
        let tail = previous
            .entries
            .drain(index + 1..)
            .take_while(|entry| entry.sent_at >= cutoff);
        for mut entry in tail {
            if let Some((opened, replayed)) = changes.get(&entry.id) {
                entry.opened_at = Some(*opened);
                if let Some(replayed_at) = replayed {
                    entry.replayed_at = Some(*replayed_at);
                }
            }
            self.entries.push(entry);
        }
        self.next_cursor = previous.next_cursor;
        self
    }
}
