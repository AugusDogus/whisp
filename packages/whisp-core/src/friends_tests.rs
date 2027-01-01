use super::*;
use crate::{
    FriendRequestsListener, FriendsListener, SessionState,
    secure_store::tests::MemoryStore,
    test_server::{MockServer, Response, SESSION_COOKIE, core_at, sign_in},
};
use std::sync::Mutex;

fn friends_payload() -> (Value, Value) {
    (
        json!([
            {"id": "u2", "name": "bea", "image": "https://cdn/b.png", "discordId": "1",
             "sent": 9, "received": 12, "bestStreak": 7, "friendsSince": 1700000000000_i64,
             "streak": 5, "shouldShowStreak": true, "bothSentToday": false,
             "isStreakAtRisk": true, "streakDayEndsAt": "2099-01-01T00:00:00.000Z",
             "lastActivityTimestamp": null, "partnerLastActivityTimestamp": null,
             "lastSentOpened": null, "lastMimeType": null, "lastMessageId": null},
            {"id": "u3", "name": "cal", "image": null, "discordId": null,
             "streak": 2, "shouldShowStreak": false, "bothSentToday": true,
             "isStreakAtRisk": false, "streakDayEndsAt": null,
             "lastActivityTimestamp": "2024-02-29T12:34:56.789Z",
             "partnerLastActivityTimestamp": null,
             "lastSentOpened": true, "lastMimeType": "video/mp4", "lastMessageId": "m1"}
        ]),
        json!({"values": {
            "0.streakDayEndsAt": ["Date"],
            "1.lastActivityTimestamp": ["Date"],
            "0.lastSentOpened": ["undefined"]
        }}),
    )
}

#[derive(Default)]
struct Rows(Mutex<Vec<Vec<Friend>>>);
impl FriendsListener for Arc<Rows> {
    fn on_friends_changed(&self, friends: Vec<Friend>) {
        self.0.lock().expect("rows").push(friends);
    }
}

#[derive(Default)]
struct Requests(Mutex<Vec<Vec<FriendRequest>>>);
impl FriendRequestsListener for Arc<Requests> {
    fn on_friend_requests_changed(&self, requests: Vec<FriendRequest>) {
        self.0.lock().expect("requests").push(requests);
    }
}

fn signed_in(server: &MockServer, root: &std::path::Path) -> (MemoryStore, Arc<WhispCore>) {
    let store = MemoryStore::default();
    sign_in(&store);
    let core = core_at(server, root, &store);
    (store, core)
}

#[tokio::test]
async fn friends_maps_streaks_and_activity_and_publishes_rows() {
    let server = MockServer::start(|request| match request.path.as_str() {
        "/api/trpc/friends.list" => {
            let (json, meta) = friends_payload();
            Response::trpc(json, Some(meta))
        }
        _ => Response::json(404, &Value::Null),
    });
    let root = tempfile::tempdir().expect("temp dir");
    let (_store, core) = signed_in(&server, root.path());
    let rows = Arc::new(Rows::default());
    let _subscription = core.subscribe_friends(Box::new(Arc::clone(&rows)));

    let friends = core.friends().await.expect("friends");
    assert_eq!(
        friends,
        vec![
            Friend {
                id: "u2".into(),
                name: "bea".into(),
                image_url: Some("https://cdn/b.png".into()),
                stats: Some(FriendshipStats {
                    sent: 9,
                    received: 12,
                    best_streak: 7,
                    since: crate::timestamp::system_time(1_700_000_000_000),
                }),
                streak: 5,
                discord_id: Some("1".into()),
                streak_expires_at: Some(crate::timestamp::system_time(4_070_908_800_000)),
                both_sent_today: false,
                unread_count: 0,
                activity: None,
                encryption_ready: true,
            },
            Friend {
                id: "u3".into(),
                name: "cal".into(),
                image_url: None,
                stats: None,
                streak: 0,
                discord_id: None,
                streak_expires_at: None,
                both_sent_today: true,
                unread_count: 0,
                activity: Some(FriendActivity::Sent {
                    media_kind: Some(MediaKind::Video),
                    at: crate::timestamp::system_time(1_709_210_096_789),
                    opened: true,
                    replayed: false,
                }),
                encryption_ready: true,
            },
        ]
    );
    assert_eq!(rows.0.lock().expect("rows").clone(), vec![friends]);
    let [request] = server.requests().try_into().expect("one request");
    assert_eq!(request.method, "GET");
    assert!(request.query.is_empty(), "no input for an input-less query");
    assert_eq!(request.header("cookie"), Some(SESSION_COOKIE));
    assert_eq!(request.header("x-trpc-source"), Some("native-ios"));
}

#[tokio::test]
async fn server_failures_map_to_typed_errors_and_keep_the_session() {
    let server =
        MockServer::start(|_| Response::trpc_error(500, "relation \"user\" does not exist"));
    let root = tempfile::tempdir().expect("temp dir");
    let (store, core) = signed_in(&server, root.path());
    assert!(matches!(
        core.friends().await,
        Err(CoreError::Server { operation, status: 500, reason, .. })
            if operation == "friends.list" && !reason.contains("relation")
    ));
    assert!(!store.values.lock().expect("values").is_empty());

    let malformed = MockServer::start(|_| {
        Response::json(200, &json!({"result": {"data": {"json": [{"id": 1}]}}}))
    });
    let core = core_at(&malformed, root.path(), &store);
    assert!(matches!(
        core.friends().await,
        Err(CoreError::ProtocolFailure { operation, .. }) if operation == "friends.list"
    ));

    let offline_url = malformed.base_url.clone();
    drop(malformed);
    let mut config = crate::config::tests::config(root.path());
    config.api_base_url = offline_url;
    let offline = WhispCore::new(config, Box::new(store.clone())).expect("core");
    assert!(matches!(
        offline.friends().await,
        Err(CoreError::Network { .. })
    ));
    assert!(!store.values.lock().expect("values").is_empty());
}

#[tokio::test]
async fn unauthorized_clears_the_session_and_publishes_signed_out() {
    let server = MockServer::start(|_| Response::trpc_error(401, "UNAUTHORIZED"));
    let root = tempfile::tempdir().expect("temp dir");
    let (store, core) = signed_in(&server, root.path());
    core.restore_session().await.expect("restore");
    assert_eq!(core.friends().await, Err(CoreError::Unauthorized));
    assert!(store.values.lock().expect("values").is_empty());
    assert_eq!(core.session_state(), SessionState::SignedOut);
    assert_eq!(core.friends().await, Err(CoreError::NotSignedIn));
}

#[tokio::test]
async fn search_users_validates_and_maps_relationships() {
    let server = MockServer::start(|request| match request.path.as_str() {
        "/api/trpc/friends.searchUsers" => Response::trpc(
            json!([
                {"id": "a", "name": "A", "image": null, "isFriend": true, "hasPendingRequest": false},
                {"id": "b", "name": "B", "image": "https://cdn/b", "isFriend": false, "hasPendingRequest": true},
                {"id": "c", "name": "C", "image": null, "isFriend": false, "hasPendingRequest": false}
            ]),
            None,
        ),
        _ => Response::json(404, &Value::Null),
    });
    let root = tempfile::tempdir().expect("temp dir");
    let (_store, core) = signed_in(&server, root.path());
    for invalid in ["", "   ", &"x".repeat(65)] {
        assert!(matches!(
            core.search_users(invalid.into()).await,
            Err(CoreError::InvalidInput { field, .. }) if field == "query"
        ));
    }
    assert!(server.requests().is_empty(), "invalid input sends nothing");
    let results = core.search_users("  Bea  ".into()).await.expect("search");
    assert_eq!(
        results
            .iter()
            .map(|r| (r.id.as_str(), r.relationship))
            .collect::<Vec<_>>(),
        [
            ("a", Relationship::Friend),
            ("b", Relationship::RequestPending),
            ("c", Relationship::None)
        ]
    );
    assert_eq!(results[1].image_url.as_deref(), Some("https://cdn/b"));
    assert_eq!(server.requests()[0].input(), json!({"query": "Bea"}));
}

#[tokio::test]
async fn friend_requests_publish_and_accept_or_decline_removes_them() {
    let server = MockServer::start(|request| match request.path.as_str() {
        "/api/trpc/friends.incomingRequests" => Response::trpc(
            json!([
                {"requestId": "r1", "fromUser": {"id": "u5", "name": "eve"}},
                {"requestId": "r2", "fromUser": {"id": "u6", "name": "fay"}},
                {"requestId": "r3", "fromUser": {"id": "u7", "name": "gus"}}
            ]),
            None,
        ),
        "/api/trpc/friends.acceptRequest" => Response::trpc(json!({"ok": true}), None),
        "/api/trpc/friends.declineRequest" => {
            let ok = request.input()["requestId"] == "r2";
            Response::trpc(json!({"ok": ok}), None)
        }
        _ => Response::json(404, &Value::Null),
    });
    let root = tempfile::tempdir().expect("temp dir");
    let (_store, core) = signed_in(&server, root.path());
    let seen = Arc::new(Requests::default());
    let _subscription = core.subscribe_friend_requests(Box::new(Arc::clone(&seen)));
    assert_eq!(core.friend_requests().await.expect("requests").len(), 3);
    assert_eq!(core.inbox_counts().friend_requests, 3);

    core.accept_friend_request("r1".into())
        .await
        .expect("accept");
    core.decline_friend_request("r2".into())
        .await
        .expect("decline");
    // A request that is no longer pending is gone from the snapshot too.
    assert!(matches!(
        core.decline_friend_request("r3".into()).await,
        Err(CoreError::NotFound { .. })
    ));
    let ids = |requests: &[FriendRequest]| {
        requests
            .iter()
            .map(|r| r.request_id.clone())
            .collect::<Vec<_>>()
    };
    let snapshots = seen.0.lock().expect("requests").clone();
    assert_eq!(
        snapshots.iter().map(|s| ids(s)).collect::<Vec<_>>(),
        vec![
            vec!["r1".to_owned(), "r2".into(), "r3".into()],
            vec!["r2".into(), "r3".into()],
            vec!["r3".into()],
            vec![],
        ]
    );
    assert_eq!(core.inbox_counts().friend_requests, 0);
    let accept = server
        .requests()
        .into_iter()
        .find(|r| r.path == "/api/trpc/friends.acceptRequest")
        .expect("accept request");
    assert_eq!(accept.method, "POST");
    assert_eq!(accept.input(), json!({"requestId": "r1"}));
}

#[tokio::test]
async fn send_request_and_remove_friend_map_server_results() {
    let server = MockServer::start(|request| match request.path.as_str() {
        "/api/trpc/friends.sendRequest" => {
            if request.input()["toUserId"] == "blocked" {
                Response::trpc_error(403, "This account is unavailable for friend requests.")
            } else {
                Response::trpc(json!({"ok": true}), None)
            }
        }
        "/api/trpc/friends.removeFriend" => {
            let ok = request.input()["friendId"] != "user-1";
            Response::trpc(json!({"ok": ok}), None)
        }
        "/api/trpc/friends.list" => {
            let (json, meta) = friends_payload();
            Response::trpc(json, Some(meta))
        }
        _ => Response::json(404, &Value::Null),
    });
    let root = tempfile::tempdir().expect("temp dir");
    let (_store, core) = signed_in(&server, root.path());
    core.send_friend_request("u9".into()).await.expect("send");
    assert!(matches!(
        core.send_friend_request("blocked".into()).await,
        Err(CoreError::Server { status: 403, reason, .. })
            if reason == "This account is unavailable for friend requests."
    ));
    assert!(matches!(
        core.send_friend_request(String::new()).await,
        Err(CoreError::InvalidInput { .. })
    ));

    core.friends().await.expect("friends");
    core.remove_friend("u2".into()).await.expect("remove");
    let remaining = core.subscribe_friends(Box::new(Arc::new(Rows::default())));
    drop(remaining);
    assert_eq!(
        core.friends
            .latest()
            .expect("rows")
            .iter()
            .map(|f| f.id.clone())
            .collect::<Vec<_>>(),
        ["u3"]
    );
    assert!(matches!(
        core.remove_friend("user-1".into()).await,
        Err(CoreError::InvalidInput { field, .. }) if field == "friend_id"
    ));
}

#[tokio::test]
async fn a_friends_fetch_finishing_after_sign_out_is_not_published() {
    let (release, wait) = std::sync::mpsc::channel::<()>();
    let wait = Mutex::new(wait);
    let server = MockServer::start_concurrent(move |request| match request.path.as_str() {
        "/api/trpc/friends.list" => {
            let _ = wait.lock().expect("wait").recv();
            let (json, meta) = friends_payload();
            Response::trpc(json, Some(meta))
        }
        _ => Response::json(200, &json!({})),
    });
    let root = tempfile::tempdir().expect("temp dir");
    let (_store, core) = signed_in(&server, root.path());
    let rows = Arc::new(Rows::default());
    let _subscription = core.subscribe_friends(Box::new(Arc::clone(&rows)));
    let fetch = {
        let core = Arc::clone(&core);
        tokio::spawn(async move { core.friends().await })
    };
    // Requests are recorded only after the handler returns; give the fetch a
    // moment to reach the blocked handler.
    tokio::time::sleep(std::time::Duration::from_millis(100)).await;
    core.sign_out().await.expect("sign out");
    release.send(()).expect("release");
    assert!(matches!(
        fetch.await.expect("join"),
        Err(CoreError::AccountChanged { .. })
    ));
    assert!(rows.0.lock().expect("rows").iter().all(Vec::is_empty));
}

#[tokio::test]
async fn sign_out_publishes_empty_friends_requests_and_counts() {
    let server = MockServer::start(|request| match request.path.as_str() {
        "/api/trpc/friends.list" => {
            let (json, meta) = friends_payload();
            Response::trpc(json, Some(meta))
        }
        "/api/trpc/friends.incomingRequests" => Response::trpc(
            json!([{"requestId": "r1", "fromUser": {"id": "u5", "name": "eve"}}]),
            None,
        ),
        _ => Response::json(200, &json!({})),
    });
    let root = tempfile::tempdir().expect("temp dir");
    let (_store, core) = signed_in(&server, root.path());
    let rows = Arc::new(Rows::default());
    let requests = Arc::new(Requests::default());
    let _rows = core.subscribe_friends(Box::new(Arc::clone(&rows)));
    let _requests = core.subscribe_friend_requests(Box::new(Arc::clone(&requests)));
    core.friends().await.expect("friends");
    core.friend_requests().await.expect("requests");
    assert_eq!(core.inbox_counts().friend_requests, 1);

    core.sign_out().await.expect("sign out");
    assert_eq!(rows.0.lock().expect("rows").last(), Some(&Vec::new()));
    assert_eq!(
        requests.0.lock().expect("requests").last(),
        Some(&Vec::new())
    );
    assert_eq!(core.inbox_counts(), crate::InboxCounts::default());
}

#[tokio::test]
async fn a_friends_fetch_started_before_removal_does_not_bring_the_friend_back() {
    // Closed after the first fetch: the next friends.list waits until reopened.
    let gate = Arc::new((Mutex::new(false), std::sync::Condvar::new()));
    let fetches = Arc::new(std::sync::atomic::AtomicUsize::new(0));
    let server = {
        let gate = Arc::clone(&gate);
        let fetches = Arc::clone(&fetches);
        MockServer::start_concurrent(move |request| match request.path.as_str() {
            "/api/trpc/friends.list" => {
                if fetches.fetch_add(1, std::sync::atomic::Ordering::SeqCst) == 0 {
                    let (open, changed) = &*gate;
                    let mut open = open.lock().expect("gate");
                    while !*open {
                        open = changed.wait(open).expect("gate");
                    }
                }
                let (json, meta) = friends_payload();
                Response::trpc(json, Some(meta))
            }
            "/api/trpc/friends.removeFriend" => Response::trpc(json!({"ok": true}), None),
            _ => Response::json(404, &Value::Null),
        })
    };
    let root = tempfile::tempdir().expect("temp dir");
    let (_store, core) = signed_in(&server, root.path());
    let stale = tokio::spawn({
        let core = Arc::clone(&core);
        async move { core.friends().await }
    });
    while fetches.load(std::sync::atomic::Ordering::SeqCst) < 1 {
        tokio::time::sleep(std::time::Duration::from_millis(5)).await;
    }
    core.remove_friend("u2".into()).await.expect("remove");
    {
        let (open, changed) = &*gate;
        *open.lock().expect("gate") = true;
        changed.notify_all();
    }
    let ids = |friends: Vec<Friend>| -> Vec<String> {
        friends.into_iter().map(|friend| friend.id).collect()
    };
    assert_eq!(ids(stale.await.expect("join").expect("stale")), ["u3"]);
    assert_eq!(ids(core.friends.latest().expect("rows")), ["u3"]);

    // A fetch started after the removal shows them again (friends again).
    assert_eq!(ids(core.friends().await.expect("friends")), ["u2", "u3"]);
}

#[test]
fn friends_without_an_encryption_device_need_an_update() {
    let row = |extra: Value| {
        let mut json = serde_json::json!({"id": "u2", "name": "bea", "image": null});
        if let (Value::Object(row), Value::Object(extra)) = (&mut json, extra) {
            row.extend(extra);
        }
        serde_json::from_value::<FriendRow>(json)
            .expect("row")
            .base()
            .encryption_ready
    };
    assert!(!row(serde_json::json!({"encryptionReady": false})));
    assert!(row(serde_json::json!({"encryptionReady": true})));
    // Older servers do not say; they delivered to everyone.
    assert!(row(serde_json::json!({})));
}

/// Like the inbox, the friend rows leave out a whisp this install cannot open
/// yet, so the server needs to know which device is asking.
#[tokio::test]
async fn the_friends_list_names_this_installs_encryption_device_once_it_exists() {
    let server = MockServer::start(|request| match request.path.as_str() {
        "/api/trpc/friends.list" => Response::trpc(json!([]), None),
        _ => Response::json(404, &Value::Null),
    });
    let root = tempfile::tempdir().expect("temp dir");
    let (_store, core) = signed_in(&server, root.path());
    core.friends()
        .await
        .expect("friends before the device exists");
    // base64url("user-1") without padding, as in the device tests.
    let mls = root.path().join("data/accounts/dXNlci0x/mls");
    std::fs::create_dir_all(&mls).expect("mls root");
    let device_id = "00000000-0000-4000-8000-000000000001";
    std::fs::write(
        mls.join("device.json"),
        json!({ "deviceId": device_id }).to_string(),
    )
    .expect("manifest");
    core.friends().await.expect("friends");
    let requests = server.requests();
    assert_eq!(
        requests[0].input(),
        Value::Null,
        "no device yet: every whisp"
    );
    assert_eq!(requests[1].input(), json!({ "deviceId": device_id }));
}

#[tokio::test]
async fn friend_history_preserves_direction_receipts_and_pagination() {
    let server = MockServer::start(|request| {
        assert_eq!(request.path, "/api/trpc/friends.history");
        assert_eq!(
            request.input(),
            json!({"friendId": "bea", "filter":"all", "cursor":"42:d", "referencesOnly":true})
        );
        Response::trpc(
            json!({"sent":71, "received":20, "nextCursor":"41:b",
            "entries":[{"id":"c","sentByMe":true,"sentAt":42000,"openedAt":null},
                       {"id":"b","sentByMe":false,"sentAt":41000,"openedAt":51000}]}),
            None,
        )
    });
    let root = tempfile::tempdir().expect("temp dir");
    let (_store, core) = signed_in(&server, root.path());
    let page = core
        .friend_history("bea".into(), crate::HistoryFilter::All, Some("42:d".into()))
        .await
        .expect("history");
    assert_eq!((page.sent, page.received), (71, 20));
    assert_eq!(page.next_cursor.as_deref(), Some("41:b"));
    assert!(page.entries[0].sent_by_me);
    assert_eq!(page.entries[0].media_kind, None);
    assert_eq!(page.entries[0].opened_at, None);
    assert!(!page.entries[1].sent_by_me);
    assert_eq!(
        page.entries[1].sent_at,
        crate::timestamp::system_time(41000)
    );
    assert_eq!(
        page.entries[1].opened_at,
        Some(crate::timestamp::system_time(51000))
    );
}

#[tokio::test]
async fn live_history_updates_older_claims_without_replacing_the_loaded_tail() {
    let now = SystemTime::now()
        .duration_since(SystemTime::UNIX_EPOCH)
        .unwrap()
        .as_millis() as i64;
    let server = MockServer::start(move |request| {
        let rows = (0..50)
            .map(|i| json!({"id":format!("item-{i}"),"sentByMe":true,"sentAt":now-1000*i}))
            .collect::<Vec<_>>();
        let input = request.input();
        let changes = if input["openedSince"].is_null() {
            vec![]
        } else {
            assert_eq!(input["openedSince"], now);
            vec![json!({"id":"older","openedAt":now})]
        };
        Response::trpc(
            json!({"sent":51,"received":0,"entries":rows,"nextCursor":"42:c","observedAt":now,"changes":changes}),
            None,
        )
    });
    let root = tempfile::tempdir().unwrap();
    let (_store, core) = signed_in(&server, root.path());
    let friend = "bea".to_owned();
    let mut page = core
        .friend_history(friend.clone(), HistoryFilter::All, None)
        .await
        .unwrap();
    assert_eq!(
        Some(page.clone()),
        core.cached_friend_history(friend.clone())
    );
    assert_eq!(server.requests().len(), 1);
    // A new delivery can push the oldest of exactly 50 loaded rows off
    // the next first page at the same time that receipt is opened.
    let mut full_page = page.clone();
    full_page.entries.remove(0);
    let mut displaced = full_page.entries.last().unwrap().clone();
    displaced.id = "older".into();
    displaced.sent_at -= std::time::Duration::from_secs(1);
    full_page.entries.push(displaced);
    let shifted = core
        .refresh_friend_history(friend.clone(), HistoryFilter::All, full_page)
        .await
        .unwrap();
    assert_eq!(
        shifted.entries[50].opened_at,
        Some(crate::timestamp::system_time(now))
    );
    let mut tail = page.entries.last().unwrap().clone();
    tail.id = "older".into();
    tail.sent_at -= std::time::Duration::from_secs(1);
    page.entries.push(tail);
    page.next_cursor = None;
    let refreshed = core
        .refresh_friend_history(friend.clone(), HistoryFilter::All, page)
        .await
        .unwrap();
    assert_eq!(refreshed.entries.len(), 51);
    assert_eq!(
        refreshed.entries[50].opened_at,
        Some(crate::timestamp::system_time(now))
    );
    assert_eq!(refreshed.next_cursor, None);
    assert_eq!(
        core.cached_friend_history(friend.clone())
            .unwrap()
            .entries
            .len(),
        50
    );
    core.forget_user(&friend).unwrap();
    assert!(core.cached_friend_history(friend.clone()).is_none());
    core.friend_history(friend.clone(), HistoryFilter::All, None)
        .await
        .unwrap();
    core.reset_account_state();
    assert!(core.cached_friend_history(friend).is_none());
}

#[test]
fn history_cache_separates_identities_and_bounds_pages() {
    let mut cache = crate::history_cache::HistoryCache::default();
    cache.remember("phone", "bea", "a", true, MediaKind::Photo);
    assert_eq!(
        cache.kind("phone", "bea", "a", true),
        Some(MediaKind::Photo)
    );
    assert_eq!(cache.kind("tablet", "bea", "a", true), None);
    assert_eq!(cache.kind("phone", "cam", "a", true), None);
    assert_eq!(cache.kind("phone", "bea", "a", false), None);
    assert_eq!(cache.kind("phone", "bea", "b", true), None);
    let now = SystemTime::now();
    let expired = FriendHistoryEntry {
        id: "x".into(),
        sent_by_me: true,
        sent_at: now - std::time::Duration::from_secs(91 * 86400),
        opened_at: None,
        replayed_at: None,
        media_kind: None,
        marker_pending: false,
    };
    let page = FriendHistoryPage {
        sent: 1,
        received: 0,
        entries: vec![expired],
        next_cursor: None,
        observed_at: Some(now),
    };
    for n in 0..9 {
        cache.put(format!("peer{n}"), page.clone());
    }
    assert!(cache.get("peer0").is_none());
    assert!(cache.get("peer8").unwrap().entries.is_empty());
    cache.forget("bea");
    assert_eq!(cache.kind("phone", "bea", "a", true), None);
}
