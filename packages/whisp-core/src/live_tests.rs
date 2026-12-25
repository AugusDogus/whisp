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

    // Icons load after a refresh returns.
    let settled = || eventually("icon work", || core.icons.lock().expect("icons").idle());

    for _ in 0..3 {
        core.poll().await;
        settled().await;
    }
    assert_eq!(syncs(&server), 1, "polls sync an unverifiable whisp once");

    core.refresh_inbox().await.expect("refresh");
    settled().await;
    assert_eq!(syncs(&server), 2, "pull to refresh retries it");
    core.poll().await;
    settled().await;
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

/// A server with `messages.listVersion`. Each test sets the state it needs.
#[derive(Default)]
struct Versioned {
    /// `None` answers 404, as servers without the procedure do.
    version: Mutex<Option<Value>>,
    /// The one group's name.
    group: Mutex<&'static str>,
    /// A path that answers 503.
    failing: Mutex<Option<&'static str>>,
    /// Paths whose connection is cut in the middle of the response.
    cut: Mutex<&'static [&'static str]>,
    /// Runs once, after this path read its rows and before it answers.
    during: Mutex<Option<During>>,
}

type During = (&'static str, Box<dyn FnOnce() + Send>);

const VERSION: &str = "/api/trpc/messages.listVersion";
const LISTS: [&str; 4] = [
    "/api/trpc/friends.incomingRequests",
    "/api/trpc/friends.list",
    "/api/trpc/groups.list",
    "/api/trpc/messages.inbox",
];

impl Versioned {
    fn set(&self, version: &str, group: &'static str) {
        *self.group.lock().expect("group") = group;
        *self.version.lock().expect("version") = Some(json!(version));
    }

    fn fail(&self, path: Option<&'static str>) {
        *self.failing.lock().expect("failing") = path;
    }

    fn cut(&self, paths: &'static [&'static str]) {
        *self.cut.lock().expect("cut") = paths;
    }

    fn during(&self, path: &'static str, run: impl FnOnce() + Send + 'static) {
        *self.during.lock().expect("hook") = Some((path, Box::new(run)));
    }

    fn respond(&self, request: &crate::test_server::Request) -> Response {
        let response = self.answer(request);
        let run = self
            .during
            .lock()
            .expect("hook")
            .take_if(|(path, _)| *path == request.path);
        if let Some((_, run)) = run {
            run();
        }
        if self
            .cut
            .lock()
            .expect("cut")
            .contains(&request.path.as_str())
        {
            // Announces chunks, then closes without the last one.
            return Response::bytes(200, b"").with_header("Transfer-Encoding", "chunked");
        }
        response
    }

    fn answer(&self, request: &crate::test_server::Request) -> Response {
        if *self.failing.lock().expect("failing") == Some(request.path.as_str()) {
            return Response::trpc_error(503, "unavailable");
        }
        match request.path.as_str() {
            VERSION => match &*self.version.lock().expect("version") {
                Some(version) => Response::trpc(version.clone(), None),
                None => Response::trpc_error(404, "No procedure"),
            },
            "/api/trpc/groups.list" => Response::trpc(
                json!([{"id": "g1", "name": *self.group.lock().expect("group"), "memberCount": 2,
                        "memberAvatars": [], "lastMessageAt": null, "lastSentByMe": false,
                        "unreadCount": 0}]),
                None,
            ),
            path if LISTS.contains(&path) => Response::trpc(json!([]), None),
            "/api/trpc/messages.markRead" | "/api/trpc/messages.cleanupIfAllRead" => {
                Response::trpc(json!({"ok": true}), None)
            }
            _ => Response::json(404, &Value::Null),
        }
    }
}

struct Polling {
    state: Arc<Versioned>,
    server: MockServer,
    store: MemoryStore,
    core: Arc<WhispCore>,
    _root: tempfile::TempDir,
}

impl Polling {
    /// A signed-in core whose first poll loaded `version`.
    async fn at(version: &str) -> Self {
        let state = Arc::new(Versioned::default());
        state.set(version, "climbers");
        let server = MockServer::start_concurrent({
            let state = Arc::clone(&state);
            move |request| state.respond(request)
        });
        let root = tempfile::tempdir().expect("temp dir");
        let store = MemoryStore::default();
        sign_in(&store);
        let core = core_at(&server, root.path(), &store);
        core.restore_session().await.expect("restore");
        let polling = Self {
            state,
            server,
            store,
            core,
            _root: root,
        };
        assert!(polling.loads().await, "the first poll loads the lists");
        polling
    }

    /// Paths one poll requested, sorted after the first.
    async fn poll(&self) -> Vec<String> {
        let before = self.server.requests().len();
        self.core.poll().await;
        let mut paths: Vec<String> = self.server.requests()[before..]
            .iter()
            .map(|request| request.path.clone())
            .collect();
        paths[1..].sort();
        paths
    }

    /// Whether a poll loads every list, having read the version first.
    /// Otherwise it must make no request but the version.
    async fn loads(&self) -> bool {
        let paths = self.poll().await;
        assert_eq!(paths[0], VERSION);
        if paths.len() > 1 {
            assert_eq!(paths[1..], LISTS);
        }
        paths.len() > 1
    }

    /// Pretends the last complete poll was `by` ago.
    fn age(&self, by: Duration) {
        let mut listed = self.core.listed.lock().expect("listed");
        let listed = listed.as_mut().expect("a complete poll");
        listed.since = Instant::now().checked_sub(by).expect("uptime");
    }

    async fn record_view(&self) {
        self.core
            .record_receipt(
                "user-1",
                crate::receipts::Receipt::new("d1", "m1", "phone", None),
            )
            .await
            .expect("view receipt");
    }

    fn group(&self) -> String {
        self.core.groups.latest().expect("groups")[0].name.clone()
    }
}

#[tokio::test]
async fn an_unchanged_version_costs_one_request_and_a_new_one_loads_every_list() {
    let polling = Polling::at("1").await;
    for _ in 0..3 {
        assert!(!polling.loads().await);
    }
    polling.state.set("2", "swimmers");
    assert!(polling.loads().await);
    assert_eq!(polling.group(), "swimmers");
    assert!(!polling.loads().await);
}

#[tokio::test]
async fn a_change_while_the_lists_load_is_loaded_by_the_next_poll() {
    let polling = Polling::at("1").await;
    polling.state.set("2", "climbers");
    let state = Arc::clone(&polling.state);
    polling
        .state
        .during("/api/trpc/groups.list", move || state.set("3", "swimmers"));
    assert!(polling.loads().await);
    assert_eq!(polling.group(), "climbers");
    assert!(polling.loads().await);
    assert_eq!(polling.group(), "swimmers");
    assert!(!polling.loads().await);
}

#[tokio::test]
async fn a_partly_failed_refresh_is_retried_until_every_list_loads() {
    let polling = Polling::at("1").await;
    for (version, path) in ["2", "3", "4", "5"].into_iter().zip(LISTS) {
        polling.state.set(version, "climbers");
        polling.state.fail(Some(path));
        assert!(polling.loads().await);
        assert!(
            polling.loads().await,
            "{path} failed, so nothing is current"
        );
        polling.state.fail(None);
        assert!(polling.loads().await);
        assert!(!polling.loads().await);
    }
}

#[tokio::test]
async fn servers_without_a_version_are_polled_as_before() {
    let polling = Polling::at("1").await;
    *polling.state.version.lock().expect("version") = None;
    assert!(polling.loads().await);
    assert!(polling.loads().await);
    // A user without a row, and a failing check, are no reason to trust the lists.
    *polling.state.version.lock().expect("version") = Some(Value::Null);
    assert!(polling.loads().await);
    assert!(polling.loads().await);
    polling.state.set("1", "climbers");
    polling.state.fail(Some(VERSION));
    assert!(polling.loads().await);
    assert!(polling.loads().await);
}

#[tokio::test]
async fn an_unchanged_version_is_trusted_for_a_minute() {
    let polling = Polling::at("1").await;
    polling.age(FULL_REFRESH - Duration::from_secs(2));
    assert!(!polling.loads().await);
    polling.age(FULL_REFRESH);
    assert!(polling.loads().await);
    assert!(!polling.loads().await);
}

#[tokio::test]
async fn a_version_never_carries_over_to_another_sign_in() {
    let polling = Polling::at("1").await;
    polling.core.sign_out().await.expect("sign out");
    sign_in(&polling.store);
    polling.core.restore_session().await.expect("restore");
    assert!(polling.loads().await, "same version, other sign-in");
    assert!(!polling.loads().await);
}

#[tokio::test]
async fn any_other_list_update_makes_the_next_poll_load_the_lists() {
    let polling = Polling::at("1").await;
    // An explicit refresh may publish rows older than the poll's.
    polling.core.groups().await.expect("groups");
    assert!(polling.loads().await);
    assert!(!polling.loads().await);
    polling.core.refresh_inbox().await.expect("inbox");
    assert!(polling.loads().await);
    assert!(!polling.loads().await);
}

#[tokio::test]
async fn a_poll_that_another_refresh_overlapped_is_not_trusted() {
    let polling = Polling::at("1").await;
    polling.state.set("2", "swimmers");
    let loading = Arc::new(AtomicBool::new(false));
    let (release, released) = std::sync::mpsc::channel::<()>();
    polling.state.during("/api/trpc/groups.list", {
        let loading = Arc::clone(&loading);
        move || {
            loading.store(true, Ordering::SeqCst);
            let _ = released.recv();
        }
    });
    let core = Arc::clone(&polling.core);
    let poll = tokio::spawn(async move { core.poll().await });
    eventually("the poll to load groups", || loading.load(Ordering::SeqCst)).await;
    polling.core.friend_requests().await.expect("requests");
    release.send(()).expect("release");
    poll.await.expect("poll");
    assert!(polling.loads().await);
    assert!(!polling.loads().await);
}

#[tokio::test]
async fn a_new_device_loads_the_lists_it_filters() {
    let polling = Polling::at("1").await;
    let session = polling.core.active_session().await.expect("session");
    polling
        .core
        .device(&session, crate::device::DeviceAccess::CreateIfMissing)
        .await
        .expect("device");
    assert!(polling.loads().await);
    assert!(!polling.loads().await);
}

#[tokio::test]
async fn unchanged_polls_still_send_a_view_receipt_that_failed_before() {
    let polling = Polling::at("1").await;
    polling.record_view().await;
    polling.state.fail(Some("/api/trpc/messages.markRead"));
    polling.core.poll().await;
    polling.core.poll().await;
    polling.state.fail(None);
    let sent = |polling: &Polling| {
        polling
            .server
            .requests()
            .iter()
            .filter(|request| request.path == "/api/trpc/messages.markRead")
            .count()
    };
    let failed = sent(&polling);
    assert!(failed >= 2, "retried on every poll");
    polling.core.poll().await;
    assert_eq!(sent(&polling), failed + 1);
    assert!(!polling.loads().await, "nothing is pending any more");
}

#[tokio::test]
async fn a_connection_lost_during_a_refresh_keeps_the_lists_and_retries() {
    let polling = Polling::at("1").await;
    polling.state.set("2", "swimmers");
    polling.state.cut(&LISTS);
    assert!(polling.loads().await);
    assert_eq!(polling.group(), "climbers");
    polling.state.cut(&[]);
    assert!(polling.loads().await);
    assert_eq!(polling.group(), "swimmers");
    assert!(!polling.loads().await);
}

#[tokio::test]
async fn a_lost_version_check_never_holds_back_a_refresh_that_is_due() {
    let polling = Polling::at("1").await;
    polling.state.cut(&[VERSION]);
    assert!(!polling.loads().await, "nothing is due");
    polling.age(FULL_REFRESH);
    polling.state.set("2", "swimmers");
    assert!(polling.loads().await, "a minute passed");
    assert_eq!(polling.group(), "swimmers");
    // Without its version that refresh vouches for nothing.
    polling.state.cut(&[]);
    assert!(polling.loads().await);
    assert!(!polling.loads().await);

    // Offline, the lists are tried once a minute, not on every poll.
    polling
        .state
        .cut(&[VERSION, LISTS[0], LISTS[1], LISTS[2], LISTS[3]]);
    polling.age(FULL_REFRESH);
    assert!(polling.loads().await);
    assert!(!polling.loads().await);
    polling.state.cut(&[]);
    assert!(polling.loads().await);
}

#[tokio::test]
async fn a_lost_version_check_never_holds_back_a_view_receipt() {
    let polling = Polling::at("1").await;
    polling.state.cut(&[VERSION]);
    polling.record_view().await;
    let paths = polling.poll().await;
    assert!(
        paths
            .iter()
            .any(|path| path == "/api/trpc/messages.markRead"),
        "{paths:?}"
    );
}

#[tokio::test]
async fn a_poll_that_could_not_read_the_device_is_not_trusted() {
    let polling = Polling::at("1").await;
    let session = polling.core.active_session().await.expect("session");
    let device = polling
        .core
        .device(&session, crate::device::DeviceAccess::CreateIfMissing)
        .await
        .expect("device");
    assert!(polling.loads().await);
    let manifest = device.root.join("device.json");
    let saved = std::fs::read(&manifest).expect("manifest");
    // Readable when the poll starts but not when it requests the lists, which
    // then include whisps this device cannot open.
    polling.state.set("2", "climbers");
    polling.state.during(VERSION, {
        let manifest = manifest.clone();
        move || std::fs::write(manifest, "damaged").expect("damage")
    });
    assert!(polling.loads().await);
    std::fs::write(&manifest, saved).expect("restore");
    assert!(polling.loads().await);
    assert!(!polling.loads().await);
}
