use super::*;
use crate::{
    FriendRequest, FriendRequestsListener, GroupInboxListener, GroupSummary, GroupsListener,
    InboxItem, InboxListener, SessionState,
    secure_store::tests::MemoryStore,
    test_server::{MockServer, Response, core_at, sign_in},
};
use serde_json::{Value, json};
use std::sync::{
    Mutex,
    atomic::{AtomicBool, Ordering},
};

const POLL: Duration = Duration::from_millis(20);

/// The latest value a listener received.
struct Latest<T>(Mutex<Option<T>>);

impl<T: Clone> Latest<T> {
    fn new() -> Arc<Self> {
        Arc::new(Self(Mutex::new(None)))
    }
    fn set(&self, value: T) {
        *self.0.lock().expect("latest") = Some(value);
    }
    fn get(&self) -> Option<T> {
        self.0.lock().expect("latest").clone()
    }
}

impl InboxListener for Arc<Latest<Vec<InboxItem>>> {
    fn on_inbox_changed(&self, items: Vec<InboxItem>) {
        self.set(items);
    }
}

impl GroupInboxListener for Arc<Latest<Vec<InboxItem>>> {
    fn on_group_inbox_changed(&self, items: Vec<InboxItem>) {
        self.set(items);
    }
}

impl FriendRequestsListener for Arc<Latest<Vec<FriendRequest>>> {
    fn on_friend_requests_changed(&self, requests: Vec<FriendRequest>) {
        self.set(requests);
    }
}

impl GroupsListener for Arc<Latest<Vec<GroupSummary>>> {
    fn on_groups_changed(&self, groups: Vec<GroupSummary>) {
        self.set(groups);
    }
}

/// A server whose lists are empty until `arrived` is set, then hold a direct
/// whisp, a group whisp, a friend request, and a group with one unread whisp.
fn server(arrived: Arc<AtomicBool>) -> MockServer {
    MockServer::start(move |request| {
        let arrived = arrived.load(Ordering::SeqCst);
        match request.path.as_str() {
            "/api/trpc/messages.inbox" if arrived => Response::trpc(
                json!([
                    {"deliveryId": "d1", "messageId": "m1", "senderId": "u2", "groupId": null,
                     "fileUrl": "/media/1", "mimeType": "image/jpeg", "thumbhash": null,
                     "createdAt": "2024-01-01T00:00:00.000Z"},
                    {"deliveryId": "gd1", "messageId": "gm1", "senderId": "u2", "groupId": "g1",
                     "fileUrl": "/media/2", "mimeType": "image/jpeg", "thumbhash": null,
                     "createdAt": "2024-01-02T00:00:00.000Z"}
                ]),
                Some(json!({"values": {"0.createdAt": ["Date"], "1.createdAt": ["Date"]}})),
            ),
            "/api/trpc/friends.incomingRequests" if arrived => Response::trpc(
                json!([{"requestId": "r1", "fromUser": {"id": "u5", "name": "eve"}}]),
                None,
            ),
            "/api/trpc/groups.list" if arrived => Response::trpc(
                json!([{"id": "g1", "name": "climbers", "memberCount": 2, "memberAvatars": [],
                        "lastMessageAt": null, "lastSentByMe": false, "unreadCount": 1}]),
                None,
            ),
            "/api/trpc/messages.inbox"
            | "/api/trpc/friends.incomingRequests"
            | "/api/trpc/groups.list" => Response::trpc(json!([]), None),
            "/api/trpc/safety.block"
            | "/api/trpc/groups.leave"
            | "/api/trpc/friends.declineRequest" => Response::trpc(json!({"ok": true}), None),
            "/api/trpc/friends.list" => Response::trpc(
                json!([{"id": "u2", "name": "bea", "image": "https://cdn.example/bea", "streak": 7, "shouldShowStreak": true}]),
                None,
            ),
            _ => Response::json(404, &Value::Null),
        }
    })
}

async fn eventually(what: &str, done: impl Fn() -> bool) {
    for _ in 0..500 {
        if done() {
            return;
        }
        tokio::time::sleep(Duration::from_millis(10)).await;
    }
    panic!("timed out waiting for {what}");
}

fn inbox_polls(server: &MockServer) -> usize {
    server
        .requests()
        .iter()
        .filter(|request| request.path == "/api/trpc/messages.inbox")
        .count()
}

#[tokio::test]
async fn whisps_requests_and_groups_that_arrive_while_foregrounded_are_published() {
    let arrived = Arc::new(AtomicBool::new(false));
    let server = server(Arc::clone(&arrived));
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    sign_in(&store);
    let core = core_at(&server, root.path(), &store);
    core.restore_session().await.expect("restore");
    let inbox = Latest::new();
    let group_inbox = Latest::new();
    let requests = Latest::new();
    let groups = Latest::new();
    let _inbox = core.subscribe_inbox(Box::new(Arc::clone(&inbox)));
    let _group_inbox = core
        .subscribe_group_inbox("g1".into(), Box::new(Arc::clone(&group_inbox)))
        .expect("group inbox");
    let _requests = core.subscribe_friend_requests(Box::new(Arc::clone(&requests)));
    let _groups = core.subscribe_groups(Box::new(Arc::clone(&groups)));
    // What a foreground activation loads.
    core.refresh_inbox().await.expect("inbox");
    core.friend_requests().await.expect("requests");
    core.groups().await.expect("groups");
    assert_eq!(inbox.get(), Some(Vec::new()));

    let _live = Arc::clone(&core).live_updates_every(POLL);
    arrived.store(true, Ordering::SeqCst);

    eventually("the direct whisp", || {
        inbox.get().is_some_and(|items| {
            items.iter().map(|i| i.delivery_id.as_str()).eq(["d1"])
                && items[0].sender_name.as_deref() == Some("bea")
        })
    })
    .await;
    eventually("the group whisp", || {
        group_inbox
            .get()
            .is_some_and(|items| items.iter().map(|i| i.delivery_id.as_str()).eq(["gd1"]))
    })
    .await;
    eventually("the friend request", || {
        requests
            .get()
            .is_some_and(|r| r.iter().map(|r| r.request_id.as_str()).eq(["r1"]))
    })
    .await;
    eventually("the group's unread whisp", || {
        groups
            .get()
            .is_some_and(|g| g.len() == 1 && g[0].unread_count == 1)
    })
    .await;
    assert_eq!(
        core.inbox_counts(),
        crate::InboxCounts {
            direct_unread: 1,
            group_unread: 1,
            friend_requests: 1
        }
    );
}

#[tokio::test]
async fn polling_stops_with_the_subscription_and_never_runs_signed_out() {
    let server = server(Arc::new(AtomicBool::new(false)));
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    let core = core_at(&server, root.path(), &store);
    assert_eq!(core.restore_session().await, Ok(SessionState::SignedOut));
    let signed_out = Arc::clone(&core).live_updates_every(POLL);
    tokio::time::sleep(POLL * 10).await;
    assert_eq!(
        server.routes(),
        Vec::<String>::new(),
        "no requests while signed out"
    );
    drop(signed_out);

    sign_in(&store);
    core.restore_session().await.expect("restore");
    let live = Arc::clone(&core).live_updates_every(POLL);
    eventually("two polls", || inbox_polls(&server) >= 2).await;
    live.cancel();
    // A poll already running finishes; none starts after it.
    tokio::time::sleep(POLL * 5).await;
    let polls = inbox_polls(&server);
    tokio::time::sleep(POLL * 10).await;
    assert_eq!(inbox_polls(&server), polls);
}

/// MLS conversation syncs the server received.
fn syncs(server: &MockServer) -> usize {
    server
        .requests()
        .iter()
        .filter(|request| request.path == "/api/trpc/mls.sync")
        .count()
}

#[tokio::test]
async fn polls_sync_a_whisp_this_device_cannot_verify_once_but_pull_to_refresh_retries() {
    let server = MockServer::start(|request| match request.path.as_str() {
        "/api/trpc/messages.inbox" => Response::trpc(
            json!([{"deliveryId": "d1", "messageId": "m1", "senderId": "u2", "groupId": null,
                    "fileUrl": "/media/1", "mimeType": "application/vnd.whisp.mls.v1",
                    "thumbhash": null, "createdAt": "2024-01-01T00:00:00.000Z",
                    "conversationId": "6f1c2a8e-3b4d-4e5f-8a9b-0c1d2e3f4a5b"}]),
            Some(json!({"values": {"0.createdAt": ["Date"]}})),
        ),
        "/api/trpc/friends.list"
        | "/api/trpc/friends.incomingRequests"
        | "/api/trpc/groups.list" => Response::trpc(json!([]), None),
        // No descriptor ever reaches this device (reinstall, new device).
        _ => Response::json(404, &Value::Null),
    });
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    sign_in(&store);
    let core = core_at(&server, root.path(), &store);
    core.restore_session().await.expect("restore");
    let session = core.active_session().await.expect("session");
    core.device(&session, crate::device::DeviceAccess::CreateIfMissing)
        .await
        .expect("device");

    for _ in 0..3 {
        core.poll().await;
    }
    assert_eq!(syncs(&server), 1, "polls sync an unverifiable whisp once");

    core.refresh_inbox().await.expect("refresh");
    assert_eq!(syncs(&server), 2, "pull to refresh retries it");
    core.poll().await;
    assert_eq!(syncs(&server), 2);
}

#[tokio::test]
async fn restores_offline_rows_and_counts_before_network_and_replaces_them_on_refresh() {
    let arrived = Arc::new(AtomicBool::new(true));
    let server = server(Arc::clone(&arrived));
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    sign_in(&store);
    let core = core_at(&server, root.path(), &store);
    core.restore_session().await.expect("restore");
    core.poll().await;
    assert_eq!(core.inbox_counts().direct_unread, 1);
    let requests = server.routes();
    let restored = core_at(&server, root.path(), &store);
    restored.restore_session().await.expect("restore from disk");
    assert_eq!(server.routes(), requests);
    assert_eq!(restored.inbox_counts(), core.inbox_counts());
    assert_eq!(restored.friends.latest(), core.friends.latest());
    let friends = restored.friends.latest().expect("restored friend");
    assert_eq!(friends[0].streak, 7);
    assert_eq!(friends[0].unread_count, 1);
    assert_eq!(
        friends[0].image_url.as_deref(),
        Some("https://cdn.example/bea")
    );
    assert_eq!(restored.groups.latest(), core.groups.latest());
    assert_eq!(
        restored.friend_requests.latest(),
        core.friend_requests.latest()
    );
    assert_eq!(restored.inbox.latest(), core.inbox.latest());
    // A cold cache is only for display. Even for a known delivery, opening
    // needs the current delivery metadata and authorization from the server.
    assert!(restored.deliveries.lock().expect("deliveries").is_empty());

    arrived.store(false, Ordering::SeqCst);
    restored.poll().await;
    let latest = core_at(&server, root.path(), &store);
    latest.restore_session().await.expect("restore empty list");
    assert_eq!(latest.inbox.latest(), Some(Vec::new()));
    assert_eq!(latest.inbox_counts(), crate::InboxCounts::default());
}

#[tokio::test]
async fn offline_snapshot_keeps_local_removals_and_filters_undelivered_receipts() {
    let server = server(Arc::new(AtomicBool::new(true)));
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    sign_in(&store);
    let core = core_at(&server, root.path(), &store);
    core.restore_session().await.expect("restore");
    core.poll().await;
    // Simulate termination after the receipt was persisted but before a
    // local read could be reflected in the list cache.
    core.record_receipt(
        "user-1",
        crate::receipts::Receipt::new("d1", "m1", "phone", None),
    )
    .await
    .expect("view receipt");
    let restored = core_at(&server, root.path(), &store);
    restored.restore_session().await.expect("restore");
    assert_eq!(restored.inbox_counts().direct_unread, 0);
    assert_eq!(
        restored.friends.latest().expect("cached friend")[0].unread_count,
        0
    );
    restored.leave_group("g1".into()).await.expect("leave");
    restored
        .decline_friend_request("r1".into())
        .await
        .expect("decline");
    restored.block_user("u2".into()).await.expect("block");

    let latest = core_at(&server, root.path(), &store);
    latest.restore_session().await.expect("restart");
    assert_eq!(latest.inbox_counts(), crate::InboxCounts::default());
    assert_eq!(latest.groups.latest(), Some(vec![]));
    assert_eq!(latest.friends.latest(), Some(vec![]));
    assert_eq!(latest.friend_requests.latest(), Some(vec![]));
}

#[tokio::test]
async fn offline_snapshot_is_encrypted_and_bound_to_this_origin_and_login() {
    let origin = server(Arc::new(AtomicBool::new(true)));
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    sign_in(&store);
    let core = core_at(&origin, root.path(), &store);
    core.restore_session().await.expect("restore");
    core.poll().await;
    let path = core.config.cache_dir.join("inbox-v1.age");
    let encrypted = std::fs::read_to_string(&path).expect("sealed snapshot");
    let key = crate::session::read_stored(&store)
        .expect("session")
        .expect("signed in")
        .lists_key
        .expect("login key");
    let bytes = whisp_mls::decode_base64(encrypted.clone()).expect("base64");
    assert!(whisp_mls::open_local(bytes.clone(), whisp_mls::generate_storage_key()).is_err());
    let snapshot = whisp_mls::open_local(bytes, key).expect("decrypt");
    assert!(snapshot.contains("climbers"));
    assert!(!snapshot.contains("/media/"));
    assert!(!snapshot.contains("token.signature"));
    core.poll().await;
    assert_eq!(
        std::fs::read_to_string(&path).expect("same file"),
        encrypted,
        "no rewrite on unchanged polls"
    );

    let other = server(Arc::new(AtomicBool::new(false)));
    let other_core = core_at(&other, root.path(), &store);
    other_core.restore_session().await.expect("changed origin");
    assert_eq!(other_core.friends.latest(), None);

    core.sign_out().await.expect("logout");
    assert!(!path.exists());
    // Even a stale copy cannot be used on a fresh login to the same account.
    std::fs::write(&path, encrypted).expect("reintroduce stale file");
    sign_in(&store);
    let fresh = core_at(&origin, root.path(), &store);
    fresh.restore_session().await.expect("fresh login");
    assert_eq!(fresh.friends.latest(), None);

    std::fs::write(&path, "not valid").expect("corrupt cache");
    let damaged = core_at(&origin, root.path(), &store);
    assert!(matches!(
        damaged.restore_session().await,
        Ok(SessionState::SignedIn { .. })
    ));
    assert_eq!(damaged.inbox.latest(), None);
    damaged.poll().await;
    assert_eq!(damaged.inbox_counts().direct_unread, 1);
}
