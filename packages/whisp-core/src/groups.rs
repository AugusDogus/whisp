//! Groups (`groups.*` tRPC), with the behavior of the removed Expo app
//! (`apps/expo/src/app/group*.tsx`, `create-group.tsx`, and
//! `hooks/useGroupMessageViewer.ts` in git history). Group whisps are
//! `whisp_mls` send jobs with a `groupId`: the server's `mls.prepare` resolves
//! the group's MLS conversation and members, so sending and opening reuse the
//! direct-whisp journal and `open_whisp`.
use crate::{
    CoreError, GroupInboxListener, GroupsListener, InboxItem, MediaKind, Subscription, WhispCore,
    friends::{OkResponse, require_id},
    inbox::Delivery,
    listeners::{self, GroupInboxChannel},
};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use std::{collections::HashMap, sync::Arc, time::SystemTime};

/// A row of the groups list.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct GroupSummary {
    pub id: String,
    pub name: String,
    pub member_count: u32,
    /// Up to four members, for the stacked group avatar.
    pub member_avatars: Vec<GroupMemberAvatar>,
    pub last_message_at: Option<SystemTime>,
    /// The newest whisp (`last_message_at`) is yours: show "Sent", else
    /// "You opened".
    pub last_sent_by_me: bool,
    /// Unread group whisps addressed to you.
    pub unread_count: u32,
    /// ID of the newest group whisp, used to match locally verified media kinds.
    #[uniffi(default)]
    #[serde(default)]
    pub last_message_id: Option<String>,
    /// Photo or video for the newest group whisp, when verified locally.
    #[uniffi(default)]
    #[serde(default)]
    pub last_media_kind: Option<MediaKind>,
    /// When `last_sent_by_me` is true, whether every recipient has opened it.
    #[uniffi(default)]
    #[serde(default)]
    pub last_opened_by_all: bool,
}

/// One group member who opened a sent group whisp.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct GroupHistoryViewer {
    pub user_id: String,
    pub name: String,
    pub opened_at: SystemTime,
}

/// One recent whisp in a group's 90-day activity feed (`groups.history`).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct GroupHistoryEntry {
    pub message_id: String,
    pub sender_id: String,
    pub sender_name: String,
    pub sender_image_url: Option<String>,
    pub sent_at: SystemTime,
    pub sent_by_me: bool,
    pub opened_by_me_at: Option<SystemTime>,
    pub opened_by: Vec<GroupHistoryViewer>,
    pub recipient_count: u32,
    pub opened_by_all: bool,
    #[uniffi(default)]
    #[serde(default)]
    pub media_kind: Option<MediaKind>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct GroupMemberAvatar {
    pub user_id: String,
    pub image_url: Option<String>,
    /// Display name for initials: from the server when it sends one, else
    /// your friend list or your own account. `None` for other members.
    #[uniffi(default)]
    pub name: Option<String>,
}

/// One group with its members (`groups.get`).
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct GroupDetails {
    pub id: String,
    pub name: String,
    pub created_by_id: String,
    pub members: Vec<GroupMember>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct GroupMember {
    pub id: String,
    pub name: String,
    pub image_url: Option<String>,
    pub discord_id: Option<String>,
}

/// Input to `enqueue_group_send`. The group's current members (other than
/// you) receive it; the server resolves membership when the job publishes.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct GroupSendRequest {
    /// Absolute path of the captured file (copied before the call returns).
    pub source_path: String,
    pub media_kind: MediaKind,
    pub group_id: String,
}

/// One group's unread whisps for `subscribe_group_inbox`, with the member
/// names of its last `group_inbox` load so inbox refreshes keep naming
/// senders who are not your friends.
pub(crate) struct GroupInbox {
    channel: Arc<GroupInboxChannel>,
    names: HashMap<String, String>,
}

impl GroupInbox {
    fn new(deliveries: &Arc<listeners::Deliveries>) -> Self {
        Self {
            channel: listeners::group_inbox_channel(deliveries),
            names: HashMap::new(),
        }
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct GroupRow {
    id: String,
    name: String,
    member_count: u32,
    member_avatars: Vec<AvatarRow>,
    #[serde(default)]
    last_message_id: Option<String>,
    last_message_at: Option<i64>,
    last_sent_by_me: bool,
    #[serde(default)]
    last_opened_by_all: bool,
    unread_count: u32,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct GroupHistoryRow {
    message_id: String,
    sender_id: String,
    sender_name: String,
    sender_image: Option<String>,
    sent_at: i64,
    sent_by_me: bool,
    opened_by_me_at: Option<i64>,
    opened_by: Vec<GroupHistoryViewerRow>,
    recipient_count: u32,
    opened_by_all: bool,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct GroupHistoryViewerRow {
    user_id: String,
    name: String,
    opened_at: i64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct AvatarRow {
    user_id: String,
    image: Option<String>,
    #[serde(default)]
    name: Option<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct DetailsRow {
    id: String,
    name: String,
    created_by_id: String,
    members: Vec<MemberRow>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct MemberRow {
    id: String,
    name: String,
    image: Option<String>,
    discord_id: Option<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Created {
    group_id: String,
}

impl From<DetailsRow> for GroupDetails {
    fn from(row: DetailsRow) -> Self {
        Self {
            id: row.id,
            name: row.name,
            created_by_id: row.created_by_id,
            members: row
                .members
                .into_iter()
                .map(|m| GroupMember {
                    id: m.id,
                    name: m.name,
                    image_url: m.image,
                    discord_id: m.discord_id,
                })
                .collect(),
        }
    }
}

#[whisp_core_macros::export]
impl WhispCore {
    /// Fetches your groups and publishes them to `subscribe_groups` listeners.
    pub async fn groups(&self) -> Result<Vec<GroupSummary>, CoreError> {
        let epoch = self.account_epoch();
        let previous = self.groups.latest();
        let session = self.active_session().await?;
        let device = self.device_input(&session).await;
        let rows = self
            .api
            .query::<Vec<GroupRow>>(&session.cookie, "groups.list", device)
            .await;
        let rows = self.authorized(&session, rows).await?;
        let mut names: HashMap<String, String> = self
            .friend_rows
            .lock()
            .map_err(|_| crate::friends::poisoned())?
            .iter()
            .flatten()
            .map(|row| (row.id.clone(), row.name.clone()))
            .collect();
        names.insert(session.account.id.clone(), session.account.name.clone());
        let known = |id: &str| names.get(id).cloned();
        let known_kinds = self.known_kinds();
        let outbox = self.outbox.latest().unwrap_or_default();
        let sent_kinds = self
            .sent_kinds
            .lock()
            .map(|kinds| kinds.clone())
            .unwrap_or_default();
        let resolve_kind = |message_id: Option<&str>| -> Option<MediaKind> {
            let id = message_id?;
            known_kinds
                .get(id)
                .copied()
                .or_else(|| sent_kinds.kind(id))
                .or_else(|| {
                    outbox
                        .iter()
                        .find(|job| job.job_id == id)
                        .map(|job| job.media_kind)
                })
        };
        let groups: Vec<GroupSummary> = rows
            .into_iter()
            .map(|row| {
                let last_media_kind = resolve_kind(row.last_message_id.as_deref());
                GroupSummary {
                    id: row.id,
                    name: row.name,
                    member_count: row.member_count,
                    member_avatars: row
                        .member_avatars
                        .into_iter()
                        .map(|a| GroupMemberAvatar {
                            name: a.name.or_else(|| known(&a.user_id)),
                            user_id: a.user_id,
                            image_url: a.image,
                        })
                        .collect(),
                    last_message_at: row.last_message_at.map(crate::timestamp::system_time),
                    last_sent_by_me: row.last_sent_by_me,
                    unread_count: row.unread_count,
                    last_message_id: row.last_message_id,
                    last_media_kind,
                    last_opened_by_all: row.last_opened_by_all,
                }
            })
            .collect();
        self.update_lists(epoch, "groups refresh", || {
            // A newer refresh, rename, leave or local view already changed
            // this list. Never write older unread counts back to disk.
            if let Some(current) = self.groups.latest()
                && previous.as_ref() != Some(&current)
            {
                return Ok(current);
            }
            self.groups.publish(groups.clone());
            self.publish_counts();
            Ok(groups)
        })
        .await
    }

    /// Delivers the last groups list immediately (if any), then every change.
    pub fn subscribe_groups(&self, listener: Box<dyn GroupsListener>) -> Arc<Subscription> {
        self.groups.subscribe(Arc::from(listener))
    }

    /// Delivers `group_id`'s unread whisps (newest first) once they are known,
    /// then every change: `group_inbox` loads, `refresh_inbox` (pushes,
    /// foreground), acknowledgments, blocks, and leaving the group (empty).
    /// Call `group_inbox` once when the screen opens to load sender names.
    pub fn subscribe_group_inbox(
        &self,
        group_id: String,
        listener: Box<dyn GroupInboxListener>,
    ) -> Result<Arc<Subscription>, CoreError> {
        require_id("group_id", &group_id)?;
        let channel = Arc::clone(
            &self
                .group_inboxes
                .lock()
                .map_err(|_| poisoned())?
                .entry(group_id)
                .or_insert_with(|| GroupInbox::new(&self.notifications))
                .channel,
        );
        Ok(channel.subscribe(Arc::from(listener)))
    }

    /// One group with its members. `NotFound` when it does not exist or you
    /// are not a member.
    pub async fn group(&self, group_id: String) -> Result<GroupDetails, CoreError> {
        require_id("group_id", &group_id)?;
        let session = self.active_session().await?;
        let row = self
            .api
            .query::<Option<DetailsRow>>(
                &session.cookie,
                "groups.get",
                Some(json!({"groupId": group_id})),
            )
            .await;
        self.authorized(&session, row)
            .await?
            .map(GroupDetails::from)
            .ok_or_else(group_not_found)
    }

    /// Creates a group with you and `member_ids` (friends only) and returns its
    /// ID. `name` is trimmed, 1 to 64 characters. Call `groups()` afterwards.
    /// `Server(403)` while sharing is unavailable (policy not accepted,
    /// suspended); `Server(400)` when a member is not a friend.
    pub async fn create_group(
        &self,
        name: String,
        member_ids: Vec<String>,
    ) -> Result<String, CoreError> {
        let name = group_name(&name)?;
        for id in &member_ids {
            require_id("member_ids", id)?;
        }
        let session = self.active_session().await?;
        let created = self
            .api
            .mutate::<Created>(
                &session.cookie,
                "groups.create",
                json!({"name": name, "memberIds": member_ids}),
            )
            .await;
        Ok(self.authorized(&session, created).await?.group_id)
    }

    /// Adds friends to a group you belong to (existing members are skipped).
    pub async fn add_group_members(
        &self,
        group_id: String,
        user_ids: Vec<String>,
    ) -> Result<(), CoreError> {
        require_id("group_id", &group_id)?;
        if user_ids.is_empty() {
            return Err(CoreError::input(
                "user_ids",
                "must contain at least one friend ID",
            ));
        }
        for id in &user_ids {
            require_id("user_ids", id)?;
        }
        self.group_mutation(
            "groups.addMembers",
            json!({"groupId": group_id, "userIds": user_ids}),
        )
        .await
    }

    /// Leaves the group (the server deletes it when the last member leaves)
    /// and removes it from the groups snapshot.
    pub async fn leave_group(&self, group_id: String) -> Result<(), CoreError> {
        require_id("group_id", &group_id)?;
        let epoch = self.account_epoch();
        self.group_mutation("groups.leave", json!({"groupId": group_id}))
            .await?;
        self.update_lists(epoch, "leaving a group", || {
            self.update_group_inbox(&group_id, |_| false)?;
            if let Some(groups) = self.groups.latest() {
                self.groups
                    .publish(groups.into_iter().filter(|g| g.id != group_id).collect());
                self.publish_counts();
            }
            Ok(())
        })
        .await
    }

    /// Renames a group (trimmed, 1 to 64 characters) and updates the groups
    /// snapshot. `Server(403)` when your account may not rename it; the old
    /// name is kept.
    pub async fn rename_group(&self, group_id: String, name: String) -> Result<(), CoreError> {
        require_id("group_id", &group_id)?;
        let name = group_name(&name)?;
        let epoch = self.account_epoch();
        self.group_mutation("groups.rename", json!({"groupId": group_id, "name": name}))
            .await?;
        self.update_lists(epoch, "renaming a group", || {
            if let Some(groups) = self.groups.latest() {
                self.groups.publish(
                    groups
                        .into_iter()
                        .map(|mut group| {
                            if group.id == group_id {
                                group.name = name.clone();
                            }
                            group
                        })
                        .collect(),
                );
            }
            Ok(())
        })
        .await
    }

    /// Unread whisps in one group (newest first), with sender names from the
    /// member list. Each item's `group_id` is set; open them with `open_whisp`
    /// like direct whisps. Empty when you are not a member.
    pub async fn group_inbox(&self, group_id: String) -> Result<Vec<InboxItem>, CoreError> {
        require_id("group_id", &group_id)?;
        let epoch = self.account_epoch();
        let mark = self.forget_mark()?;
        let session = self.active_session().await?;
        // Shown whisps whose read is not confirmed yet stay hidden.
        let pending = self.pending_receipts(&session).await?;
        self.remember_receipts(epoch, pending)?;
        let input = json!({"groupId": group_id});
        let device = self.device_input(&session).await;
        let mut inbox_input = input.clone();
        if let Some(device) = &device {
            inbox_input["deviceId"] = device["deviceId"].clone();
        }
        let (deliveries, details) = tokio::join!(
            self.api
                .query::<Vec<Delivery>>(&session.cookie, "groups.inbox", Some(inbox_input)),
            self.api
                .query::<Option<DetailsRow>>(&session.cookie, "groups.get", Some(input)),
        );
        let mut deliveries = self.authorized(&session, deliveries).await?;
        let names: HashMap<String, String> = self
            .authorized(&session, details)
            .await?
            .map(|row| row.members.into_iter().map(|m| (m.id, m.name)).collect())
            .unwrap_or_default();
        for delivery in &mut deliveries {
            delivery.group_id = Some(group_id.clone());
        }
        deliveries.sort_by_key(|d| std::cmp::Reverse(d.created_at));
        let local = self.local_kinds(&session, &deliveries).await;
        let mut needs_sync = false;
        let items = self.in_account(epoch, "group inbox refresh", || {
            let forgets = self.forgotten_since(mark)?;
            let acknowledged = self
                .acknowledged
                .lock()
                .map_err(|_| crate::friends::poisoned())?;
            let known = self.known_kinds();
            let sent_kinds = self
                .sent_kinds
                .lock()
                .map(|kinds| kinds.clone())
                .unwrap_or_default();
            let mut cache = self
                .deliveries
                .lock()
                .map_err(|_| crate::friends::poisoned())?;
            let items: Vec<InboxItem> = deliveries
                .into_iter()
                .filter(|d| {
                    !acknowledged.viewed(&d.delivery_id) && !forgets.hides_sender(&d.sender_id)
                })
                .map(|d| {
                    let verified = known
                        .get(&d.message_id)
                        .or_else(|| local.get(&d.message_id))
                        .copied()
                        .or_else(|| sent_kinds.kind(&d.message_id));
                    let item = d.item(names.get(&d.sender_id).cloned(), verified);
                    if item.media_kind.is_none() {
                        needs_sync = true;
                    }
                    cache.insert(d.delivery_id.clone(), d);
                    item
                })
                .collect();
            drop(cache);
            let channel = {
                let mut inboxes = self.group_inboxes.lock().map_err(|_| poisoned())?;
                let inbox = inboxes
                    .entry(group_id)
                    .or_insert_with(|| GroupInbox::new(&self.notifications));
                inbox.names = names;
                Arc::clone(&inbox.channel)
            };
            channel.publish(items.clone());
            self.lists_updated();
            drop(acknowledged);
            Ok(items)
        })?;
        if needs_sync {
            self.load_group_icons(session, epoch, mark, device);
        }
        Ok(items)
    }

    /// Recent 90-day activity in one group (sent and received whisps, newest
    /// first), including who opened each sent whisp and locally verified media
    /// kinds. Empty when you are not a member.
    pub async fn group_history(
        &self,
        group_id: String,
    ) -> Result<Vec<GroupHistoryEntry>, CoreError> {
        require_id("group_id", &group_id)?;
        let session = self.active_session().await?;
        let rows = self
            .api
            .query::<Vec<GroupHistoryRow>>(
                &session.cookie,
                "groups.history",
                Some(json!({"groupId": group_id})),
            )
            .await;
        let rows = self.authorized(&session, rows).await?;
        let known_kinds = self.known_kinds();
        let outbox = self.outbox.latest().unwrap_or_default();
        let sent_kinds = self
            .sent_kinds
            .lock()
            .map(|kinds| kinds.clone())
            .unwrap_or_default();
        Ok(rows
            .into_iter()
            .map(|row| {
                let media_kind = known_kinds
                    .get(&row.message_id)
                    .copied()
                    .or_else(|| sent_kinds.kind(&row.message_id))
                    .or_else(|| {
                        outbox
                            .iter()
                            .find(|job| job.job_id == row.message_id)
                            .map(|job| job.media_kind)
                    });
                GroupHistoryEntry {
                    message_id: row.message_id,
                    sender_id: row.sender_id,
                    sender_name: row.sender_name,
                    sender_image_url: row.sender_image,
                    sent_at: crate::timestamp::system_time(row.sent_at),
                    sent_by_me: row.sent_by_me,
                    opened_by_me_at: row.opened_by_me_at.map(crate::timestamp::system_time),
                    opened_by: row
                        .opened_by
                        .into_iter()
                        .map(|viewer| GroupHistoryViewer {
                            user_id: viewer.user_id,
                            name: viewer.name,
                            opened_at: crate::timestamp::system_time(viewer.opened_at),
                        })
                        .collect(),
                    recipient_count: row.recipient_count,
                    opened_by_all: row.opened_by_all,
                    media_kind,
                }
            })
            .collect())
    }

    /// Queues a group whisp; behaves like `enqueue_send` (schedule the worker
    /// for the returned job ID). The outbox item has `group_id` set and no
    /// `recipient_ids`.
    pub async fn enqueue_group_send(&self, request: GroupSendRequest) -> Result<String, CoreError> {
        crate::client::require_absolute("source_path", &request.source_path)?;
        require_id("group_id", &request.group_id)?;
        self.enqueue_job(
            request.source_path,
            request.media_kind,
            Vec::new(),
            Some(request.group_id),
        )
        .await
    }
}

impl WhispCore {
    async fn group_mutation(&self, path: &str, input: Value) -> Result<(), CoreError> {
        let session = self.active_session().await?;
        let result = self
            .api
            .mutate::<OkResponse>(&session.cookie, path, input)
            .await;
        self.authorized(&session, result).await.map(drop)
    }

    /// Republishes `group_id`'s inbox (if loaded) keeping the items `keep`
    /// accepts. Run under `in_account`.
    pub(crate) fn update_group_inbox(
        &self,
        group_id: &str,
        keep: impl Fn(&InboxItem) -> bool,
    ) -> Result<(), CoreError> {
        let channel = self
            .group_inboxes
            .lock()
            .map_err(|_| poisoned())?
            .get(group_id)
            .map(|inbox| Arc::clone(&inbox.channel));
        if let Some(channel) = channel
            && let Some(items) = channel.latest()
        {
            channel.publish(items.into_iter().filter(|item| keep(item)).collect());
        }
        Ok(())
    }

    /// Drops `user_id`'s whisps from every loaded group inbox (after a block).
    pub(crate) fn forget_group_sender(&self, user_id: &str) -> Result<(), CoreError> {
        let ids: Vec<String> = self
            .group_inboxes
            .lock()
            .map_err(|_| poisoned())?
            .keys()
            .cloned()
            .collect();
        for id in ids {
            self.update_group_inbox(&id, |item| item.sender_id != user_id)?;
        }
        Ok(())
    }

    /// Publishes every subscribed group's unread whisps from a full
    /// `messages.inbox` refresh (already filtered and sorted newest first).
    /// Senders are named from the group's last load, else from `friends`.
    pub(crate) fn publish_group_inboxes(
        &self,
        deliveries: &[Delivery],
        friends: &HashMap<String, String>,
        known: &HashMap<String, MediaKind>,
        local: &HashMap<String, MediaKind>,
    ) -> Result<(), CoreError> {
        let sent_kinds = self
            .sent_kinds
            .lock()
            .map(|kinds| kinds.clone())
            .unwrap_or_default();
        let updates: Vec<(Arc<GroupInboxChannel>, Vec<InboxItem>)> = self
            .group_inboxes
            .lock()
            .map_err(|_| poisoned())?
            .iter()
            .map(|(group_id, inbox)| {
                let items = deliveries
                    .iter()
                    .filter(|d| d.group_id.as_deref() == Some(group_id.as_str()))
                    .map(|d| {
                        let name = inbox.names.get(&d.sender_id).or(friends.get(&d.sender_id));
                        let verified = known
                            .get(&d.message_id)
                            .or_else(|| local.get(&d.message_id))
                            .copied()
                            .or_else(|| sent_kinds.kind(&d.message_id));
                        d.item(name.cloned(), verified)
                    })
                    .collect();
                (Arc::clone(&inbox.channel), items)
            })
            .collect();
        for (channel, items) in updates {
            channel.publish(items);
        }
        Ok(())
    }

    /// Already-known media kinds across every loaded group inbox.
    pub(crate) fn group_inbox_kinds(&self) -> HashMap<String, MediaKind> {
        let Ok(inboxes) = self.group_inboxes.lock() else {
            return HashMap::new();
        };
        let mut map = HashMap::new();
        for inbox in inboxes.values() {
            if let Some(items) = inbox.channel.latest() {
                for item in items {
                    if let Some(kind) = item.media_kind {
                        map.entry(item.message_id).or_insert(kind);
                    }
                }
            }
        }
        map
    }

    /// Updates loaded group inboxes and `GroupSummary.last_media_kind` in place
    /// when background icon work resolves encrypted group descriptors.
    pub(crate) fn apply_group_kinds(
        &self,
        kinds: &HashMap<String, MediaKind>,
    ) -> Result<(), CoreError> {
        let updates: Vec<(Arc<GroupInboxChannel>, Vec<InboxItem>)> = self
            .group_inboxes
            .lock()
            .map_err(|_| poisoned())?
            .values()
            .filter_map(|inbox| {
                let mut items = inbox.channel.latest()?;
                let mut changed = false;
                for item in &mut items {
                    if item.media_kind.is_none()
                        && let Some(kind) = kinds.get(&item.message_id).copied()
                    {
                        item.media_kind = Some(kind);
                        changed = true;
                    }
                }
                changed.then(|| (Arc::clone(&inbox.channel), items))
            })
            .collect();
        for (channel, items) in updates {
            channel.publish(items);
        }
        self.refresh_group_summary_kinds(kinds);
        Ok(())
    }

    /// Updates `GroupSummary.last_media_kind` from resolved `kinds`, `sent_kinds`,
    /// and active `outbox` jobs without changing ordering or unread counts.
    pub(crate) fn refresh_group_summary_kinds(&self, extra: &HashMap<String, MediaKind>) {
        let Some(groups) = self.groups.latest() else {
            return;
        };
        let outbox = self.outbox.latest().unwrap_or_default();
        let sent_kinds = self
            .sent_kinds
            .lock()
            .map(|kinds| kinds.clone())
            .unwrap_or_default();
        let mut changed = false;
        let updated: Vec<GroupSummary> = groups
            .into_iter()
            .map(|mut group| {
                if group.last_media_kind.is_none()
                    && let Some(id) = group.last_message_id.as_deref()
                {
                    let resolved = extra
                        .get(id)
                        .copied()
                        .or_else(|| sent_kinds.kind(id))
                        .or_else(|| {
                            outbox
                                .iter()
                                .find(|job| job.job_id == id)
                                .map(|job| job.media_kind)
                        });
                    if let Some(kind) = resolved {
                        group.last_media_kind = Some(kind);
                        changed = true;
                    }
                }
                group
            })
            .collect();
        if changed {
            self.groups.publish(updated);
        }
    }

    /// Empties loaded group inboxes and forgets member names (account reset).
    /// Subscriptions stay attached for the next account.
    pub(crate) fn reset_group_inboxes(&self) {
        let channels: Vec<Arc<GroupInboxChannel>> = match self.group_inboxes.lock() {
            Ok(mut inboxes) => inboxes
                .values_mut()
                .map(|inbox| {
                    inbox.names.clear();
                    Arc::clone(&inbox.channel)
                })
                .collect(),
            Err(_) => return,
        };
        for channel in channels {
            if channel.latest().is_some() {
                channel.publish(Vec::new());
            }
        }
    }

    /// One fewer unread whisp in `group_id` after an acknowledgment.
    pub(crate) fn decrement_group_unread(&self, group_id: &str) {
        if let Some(groups) = self.groups.latest() {
            self.groups.publish(
                groups
                    .into_iter()
                    .map(|mut group| {
                        if group.id == group_id {
                            group.unread_count = group.unread_count.saturating_sub(1);
                        }
                        group
                    })
                    .collect(),
            );
        }
    }
}

fn group_name(name: &str) -> Result<String, CoreError> {
    let name = name.trim();
    if name.is_empty() || name.encode_utf16().count() > 64 {
        return Err(CoreError::input("name", "must be 1 to 64 characters"));
    }
    Ok(name.to_owned())
}

fn poisoned() -> CoreError {
    CoreError::storage("group inboxes", "the in-memory group inboxes are poisoned")
}

fn group_not_found() -> CoreError {
    CoreError::NotFound {
        what: "This group".into(),
    }
}

#[cfg(test)]
#[path = "groups_tests.rs"]
mod tests;
