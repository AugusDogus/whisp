use super::*;
use crate::{
    InboxItem, MediaKind,
    secure_store::tests::MemoryStore,
    test_server::{MockServer, Response, core_at, sign_in},
};
use std::sync::{Arc, Mutex};

fn core_with(status: &'static str) -> (MockServer, tempfile::TempDir, Arc<WhispCore>) {
    let server = MockServer::start(move |request| match request.path.as_str() {
        "/api/trpc/safety.status" => Response::trpc(json!({"status": status}), None),
        "/api/trpc/safety.blockedUsers" => {
            Response::trpc(json!([{"id": "u5", "name": "eve", "image": null}]), None)
        }
        "/api/trpc/safety.report" if request.input()["userId"] == "limited" => {
            Response::trpc_error(429, "You have reached the daily report limit.")
        }
        "/api/trpc/safety.acceptPolicy"
        | "/api/trpc/safety.block"
        | "/api/trpc/safety.unblock"
        | "/api/trpc/safety.report" => Response::trpc(json!({"ok": true}), None),
        _ => Response::json(404, &Value::Null),
    });
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    sign_in(&store);
    let core = core_at(&server, root.path(), &store);
    (server, root, core)
}

#[test]
fn policy_version_matches_the_validators_package() {
    let source = include_str!("../../validators/src/safety.ts");
    assert!(
        source.contains(&format!(
            "CONTENT_POLICY_VERSION = \"{CONTENT_POLICY_VERSION}\""
        )),
        "update CONTENT_POLICY_VERSION together with packages/validators"
    );
    assert_eq!(content_policy_version(), CONTENT_POLICY_VERSION);
}

#[tokio::test]
async fn status_maps_every_server_state() {
    for (wire, expected) in [
        ("allowed", SafetyStatus::Allowed),
        (
            "acceptance_required",
            SafetyStatus::AcceptanceRequired {
                policy_version: CONTENT_POLICY_VERSION.into(),
            },
        ),
        ("suspended", SafetyStatus::Suspended),
        ("unavailable", SafetyStatus::Unavailable),
    ] {
        let (_server, _root, core) = core_with(wire);
        assert_eq!(core.safety_status().await, Ok(expected));
    }
    let (_server, _root, core) = core_with("banished");
    assert!(matches!(
        core.safety_status().await,
        Err(CoreError::ProtocolFailure { .. })
    ));
}

#[tokio::test]
async fn accept_report_and_unblock_send_the_server_inputs() {
    let (server, _root, core) = core_with("allowed");
    core.accept_content_policy().await.expect("accept");
    core.report_user(ReportRequest {
        user_id: "u5".into(),
        reason: ReportReason::SexualContent,
        details: "  context  ".into(),
    })
    .await
    .expect("report");
    core.unblock_user("u5".into()).await.expect("unblock");
    let inputs: Vec<Value> = server.requests().iter().map(|r| r.input()).collect();
    assert_eq!(
        inputs,
        [
            json!({"version": CONTENT_POLICY_VERSION}),
            json!({"userId": "u5", "reason": "sexual_content", "details": "context"}),
            json!({"userId": "u5"}),
        ]
    );
    assert!(matches!(
        core.report_user(ReportRequest {
            user_id: "limited".into(),
            reason: ReportReason::Spam,
            details: String::new(),
        })
        .await,
        Err(CoreError::Server { status: 429, .. })
    ));
    assert!(matches!(
        core.report_user(ReportRequest {
            user_id: "u5".into(),
            reason: ReportReason::Other,
            details: "x".repeat(2001),
        })
        .await,
        Err(CoreError::InvalidInput { field, .. }) if field == "details"
    ));
    assert_eq!(
        core.blocked_users().await,
        Ok(vec![BlockedUser {
            id: "u5".into(),
            name: "eve".into(),
            image_url: None
        }])
    );
}

#[tokio::test]
async fn blocking_drops_the_user_from_every_local_snapshot() {
    let (_server, _root, core) = core_with("allowed");
    let item = |sender: &str| InboxItem {
        delivery_id: format!("d-{sender}"),
        message_id: format!("m-{sender}"),
        sender_id: sender.into(),
        sender_name: None,
        received_at: std::time::SystemTime::UNIX_EPOCH,
        media_kind: Some(MediaKind::Photo),
        group_id: None,
    };
    core.inbox.publish(vec![item("u5"), item("u2")]);
    core.friend_requests.publish(vec![crate::FriendRequest {
        request_id: "r1".into(),
        from_user_id: "u5".into(),
        from_name: "eve".into(),
    }]);
    let rows: Vec<crate::friends::FriendRow> = serde_json::from_value(json!([
        {"id": "u5", "name": "eve", "image": null},
        {"id": "u2", "name": "bea", "image": null}
    ]))
    .expect("rows");
    core.store_friend_rows(rows).expect("rows");
    core.publish_views();
    struct Seen(Mutex<Vec<crate::InboxCounts>>);
    impl crate::InboxCountsListener for Arc<Seen> {
        fn on_inbox_counts_changed(&self, counts: crate::InboxCounts) {
            self.0.lock().expect("seen").push(counts);
        }
    }
    let seen = Arc::new(Seen(Mutex::new(Vec::new())));
    let _subscription = core.subscribe_inbox_counts(Box::new(Arc::clone(&seen)));

    core.block_user("u5".into()).await.expect("block");
    assert_eq!(
        core.inbox
            .latest()
            .expect("inbox")
            .iter()
            .map(|i| i.sender_id.clone())
            .collect::<Vec<_>>(),
        ["u2"]
    );
    assert_eq!(core.friend_requests.latest(), Some(Vec::new()));
    assert_eq!(
        core.friends
            .latest()
            .expect("friends")
            .iter()
            .map(|f| f.id.clone())
            .collect::<Vec<_>>(),
        ["u2"]
    );
    assert_eq!(
        seen.0.lock().expect("seen").last(),
        Some(&crate::InboxCounts {
            direct_unread: 1,
            group_unread: 0,
            friend_requests: 0
        })
    );
}

#[tokio::test]
async fn fetches_started_before_a_block_do_not_bring_the_user_back() {
    // Every read waits at the gate until the block finished.
    let gate = Arc::new((Mutex::new(false), std::sync::Condvar::new()));
    let waiting = Arc::new(std::sync::atomic::AtomicUsize::new(0));
    let server = {
        let gate = Arc::clone(&gate);
        let waiting = Arc::clone(&waiting);
        MockServer::start_concurrent(move |request| {
            if request.path == "/api/trpc/safety.block" {
                return Response::trpc(json!({"ok": true}), None);
            }
            waiting.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
            let (open, changed) = &*gate;
            let mut open = open.lock().expect("gate");
            while !*open {
                open = changed.wait(open).expect("gate");
            }
            drop(open);
            let delivery = |id: &str, sender: &str| {
                json!({"deliveryId": id, "messageId": format!("m-{id}"), "senderId": sender,
                       "groupId": null, "fileUrl": "/media", "mimeType": "image/jpeg",
                       "createdAt": "2024-01-01T00:00:00.000Z"})
            };
            let dates = Some(json!({"values": {"0.createdAt": ["Date"], "1.createdAt": ["Date"]}}));
            match request.path.as_str() {
                "/api/trpc/messages.inbox" | "/api/trpc/groups.inbox" => {
                    Response::trpc(json!([delivery("d5", "u5"), delivery("d2", "u2")]), dates)
                }
                "/api/trpc/friends.list" => Response::trpc(
                    json!([{"id": "u5", "name": "eve", "image": null},
                           {"id": "u2", "name": "bea", "image": null}]),
                    None,
                ),
                "/api/trpc/friends.incomingRequests" => Response::trpc(
                    json!([{"requestId": "r5", "fromUser": {"id": "u5", "name": "eve"}}]),
                    None,
                ),
                "/api/trpc/groups.get" => Response::trpc(Value::Null, None),
                _ => Response::json(404, &Value::Null),
            }
        })
    };
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    sign_in(&store);
    let core = core_at(&server, root.path(), &store);

    let inbox = tokio::spawn({
        let core = Arc::clone(&core);
        async move { core.refresh_inbox().await }
    });
    let friends = tokio::spawn({
        let core = Arc::clone(&core);
        async move { core.friends().await }
    });
    let requests = tokio::spawn({
        let core = Arc::clone(&core);
        async move { core.friend_requests().await }
    });
    let group = tokio::spawn({
        let core = Arc::clone(&core);
        async move { core.group_inbox("g1".into()).await }
    });
    // messages.inbox, friends.list (twice), incomingRequests, groups.inbox, groups.get.
    while waiting.load(std::sync::atomic::Ordering::SeqCst) < 6 {
        tokio::time::sleep(std::time::Duration::from_millis(5)).await;
    }
    core.block_user("u5".into()).await.expect("block");
    {
        let (open, changed) = &*gate;
        *open.lock().expect("gate") = true;
        changed.notify_all();
    }
    let senders = |items: Vec<InboxItem>| -> Vec<String> {
        items.into_iter().map(|item| item.sender_id).collect()
    };
    assert_eq!(senders(inbox.await.expect("join").expect("inbox")), ["u2"]);
    assert_eq!(senders(group.await.expect("join").expect("group")), ["u2"]);
    let ids = |friends: Vec<crate::Friend>| -> Vec<String> {
        friends.into_iter().map(|friend| friend.id).collect()
    };
    assert_eq!(ids(friends.await.expect("join").expect("friends")), ["u2"]);
    assert_eq!(requests.await.expect("join").expect("requests"), Vec::new());

    assert_eq!(senders(core.inbox.latest().expect("inbox")), ["u2"]);
    assert_eq!(ids(core.friends.latest().expect("friends")), ["u2"]);
    assert_eq!(core.friend_requests.latest(), Some(Vec::new()));
    let cached = core.deliveries.lock().expect("deliveries");
    assert!(
        cached.values().all(|d| d.sender_id != "u5"),
        "{:?}",
        cached.keys()
    );
}
