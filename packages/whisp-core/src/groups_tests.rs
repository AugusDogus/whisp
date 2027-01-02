use super::*;
use crate::{
    InboxCountsListener, OutboxStatus, SendStep,
    secure_store::tests::MemoryStore,
    test_server::{MockServer, Response, core_at, sign_in},
};
use std::sync::Mutex;

fn groups_payload() -> (Value, Value) {
    (
        json!([
            {"id": "g1", "name": "climbers", "memberCount": 3,
             "memberAvatars": [{"userId": "user-1", "image": null}, {"userId": "u2", "image": "https://cdn/2"}],
             "lastMessageAt": "2024-03-01T00:00:00.000Z", "lastSentByMe": true, "unreadCount": 2},
            {"id": "g2", "name": "family", "memberCount": 1, "memberAvatars": [],
             "lastMessageAt": null, "lastSentByMe": false, "unreadCount": 0}
        ]),
        json!({"values": {"0.lastMessageAt": ["Date"]}}),
    )
}

fn details() -> Value {
    json!({"id": "g1", "name": "climbers", "createdById": "user-1", "members": [
        {"id": "user-1", "name": "augie", "image": null, "discordId": "10"},
        {"id": "u2", "name": "bea", "image": "https://cdn/2", "discordId": null}
    ]})
}

fn server() -> MockServer {
    MockServer::start(|request| match request.path.as_str() {
        "/api/trpc/groups.list" => {
            let (json, meta) = groups_payload();
            Response::trpc(json, Some(meta))
        }
        "/api/trpc/groups.get" => {
            if request.input()["groupId"] == "g1" {
                Response::trpc(details(), None)
            } else {
                Response::trpc(Value::Null, None)
            }
        }
        "/api/trpc/groups.inbox" => Response::trpc(
            json!([
                {"deliveryId": "gd1", "messageId": "gm1", "senderId": "u2",
                 "fileUrl": "/media/1", "mimeType": "application/vnd.whisp.mls.v1",
                 "createdAt": "2024-03-01T00:00:00.000Z"},
                {"deliveryId": "gd2", "messageId": "gm2", "senderId": "u9",
                 "fileUrl": "/media/2", "mimeType": "video/mp4",
                 "createdAt": "2024-03-02T00:00:00.000Z"}
            ]),
            Some(json!({"values": {"0.createdAt": ["Date"], "1.createdAt": ["Date"]}})),
        ),
        "/api/trpc/groups.create" => Response::trpc(json!({"groupId": "g-new"}), None),
        "/api/trpc/groups.addMembers" | "/api/trpc/groups.leave" => {
            Response::trpc(json!({"ok": true}), None)
        }
        "/api/trpc/groups.rename" => {
            if request.input()["groupId"] == "g2" {
                Response::trpc_error(
                    403,
                    "This group cannot be renamed with your current account permissions or contact settings. The existing name is unchanged.",
                )
            } else {
                Response::trpc(json!({"ok": true}), None)
            }
        }
        "/api/trpc/mls.prepare" => Response::trpc(
            json!({"conversations": [], "deviceIdentityValidated": true}),
            None,
        ),
        _ => Response::json(404, &Value::Null),
    })
}

/// One group inbox snapshot as `(delivery ID, sender name)` pairs.
type Snapshot = Vec<(String, Option<String>)>;

#[derive(Default)]
struct GroupInboxRecorder(Mutex<Vec<Snapshot>>);

impl GroupInboxListener for Arc<GroupInboxRecorder> {
    fn on_group_inbox_changed(&self, items: Vec<InboxItem>) {
        self.0.lock().expect("recorder").push(
            items
                .into_iter()
                .map(|item| (item.delivery_id, item.sender_name))
                .collect(),
        );
    }
}

impl GroupInboxRecorder {
    fn last(&self) -> Option<Snapshot> {
        self.0.lock().expect("recorder").last().cloned()
    }
}

fn seen(pairs: &[(&str, Option<&str>)]) -> Option<Snapshot> {
    Some(
        pairs
            .iter()
            .map(|(id, name)| ((*id).to_owned(), name.map(str::to_owned)))
            .collect(),
    )
}

fn core(server: &MockServer, root: &std::path::Path) -> Arc<WhispCore> {
    let store = MemoryStore::default();
    sign_in(&store);
    core_at(server, root, &store)
}

#[derive(Default)]
struct Counts(Mutex<Vec<crate::InboxCounts>>);
impl InboxCountsListener for Arc<Counts> {
    fn on_inbox_counts_changed(&self, counts: crate::InboxCounts) {
        self.0.lock().expect("counts").push(counts);
    }
}

#[tokio::test]
async fn groups_list_maps_and_publishes_with_unread_counts() {
    let server = server();
    let root = tempfile::tempdir().expect("temp dir");
    let core = core(&server, root.path());
    let counts = Arc::new(Counts::default());
    let _subscription = core.subscribe_inbox_counts(Box::new(Arc::clone(&counts)));
    let groups = core.groups().await.expect("groups");
    assert_eq!(
        groups[0],
        GroupSummary {
            id: "g1".into(),
            name: "climbers".into(),
            member_count: 3,
            member_avatars: vec![
                GroupMemberAvatar {
                    user_id: "user-1".into(),
                    image_url: None,
                    name: Some("augie".into()),
                },
                GroupMemberAvatar {
                    user_id: "u2".into(),
                    image_url: Some("https://cdn/2".into()),
                    name: None,
                },
            ],
            last_message_at: Some(crate::timestamp::system_time(1_709_251_200_000)),
            last_sent_by_me: true,
            unread_count: 2,
            last_message_id: None,
            last_media_kind: None,
            last_opened_by_all: false,
        }
    );
    assert_eq!(groups[1].last_message_at, None);
    assert_eq!(core.groups.latest(), Some(groups));
    assert_eq!(
        counts
            .0
            .lock()
            .expect("counts")
            .last()
            .map(|c| c.group_unread),
        Some(2)
    );
}

#[tokio::test]
async fn group_details_and_missing_groups() {
    let server = server();
    let root = tempfile::tempdir().expect("temp dir");
    let core = core(&server, root.path());
    let group = core.group("g1".into()).await.expect("group");
    assert_eq!(group.created_by_id, "user-1");
    assert_eq!(
        group.members[0],
        GroupMember {
            id: "user-1".into(),
            name: "augie".into(),
            image_url: None,
            discord_id: Some("10".into())
        }
    );
    assert!(matches!(
        core.group("gone".into()).await,
        Err(CoreError::NotFound { what }) if what == "This group"
    ));
}

#[tokio::test]
async fn create_add_rename_and_leave_validate_and_update_snapshots() {
    let server = server();
    let root = tempfile::tempdir().expect("temp dir");
    let core = core(&server, root.path());
    for name in ["", "   ", &"n".repeat(65)] {
        assert!(matches!(
            core.create_group(name.into(), vec!["u2".into()]).await,
            Err(CoreError::InvalidInput { field, .. }) if field == "name"
        ));
    }
    assert!(matches!(
        core.add_group_members("g1".into(), Vec::new()).await,
        Err(CoreError::InvalidInput { field, .. }) if field == "user_ids"
    ));
    assert!(server.requests().is_empty());

    assert_eq!(
        core.create_group(" crew ".into(), vec!["u2".into()]).await,
        Ok("g-new".into())
    );
    core.add_group_members("g1".into(), vec!["u3".into()])
        .await
        .expect("add");
    core.groups().await.expect("groups");
    core.rename_group("g1".into(), " boulderers ".into())
        .await
        .expect("rename");
    assert!(matches!(
        core.rename_group("g2".into(), "x".into()).await,
        Err(CoreError::Server { status: 403, .. })
    ));
    core.leave_group("g2".into()).await.expect("leave");
    let groups = core.groups.latest().expect("groups");
    assert_eq!(
        groups
            .iter()
            .map(|g| (g.id.as_str(), g.name.as_str()))
            .collect::<Vec<_>>(),
        [("g1", "boulderers")]
    );
    let inputs: Vec<(String, Value)> = server
        .requests()
        .into_iter()
        .filter(|r| r.method == "POST")
        .map(|r| (r.path.clone(), r.input()))
        .collect();
    assert_eq!(
        inputs[0],
        (
            "/api/trpc/groups.create".into(),
            json!({"name": "crew", "memberIds": ["u2"]})
        )
    );
    assert_eq!(inputs[1].1, json!({"groupId": "g1", "userIds": ["u3"]}));
    assert_eq!(inputs[2].1, json!({"groupId": "g1", "name": "boulderers"}));
}

#[tokio::test]
async fn group_inbox_names_senders_and_caches_deliveries_for_opening() {
    let server = server();
    let root = tempfile::tempdir().expect("temp dir");
    let core = core(&server, root.path());
    let items = core.group_inbox("g1".into()).await.expect("inbox");
    assert_eq!(
        items
            .iter()
            .map(|i| (
                i.delivery_id.as_str(),
                i.sender_name.as_deref(),
                i.media_kind,
                i.group_id.as_deref()
            ))
            .collect::<Vec<_>>(),
        [
            ("gd2", None, Some(MediaKind::Video), Some("g1")),
            ("gd1", Some("bea"), None, Some("g1")),
        ]
    );
    let cached = core.deliveries.lock().expect("cache");
    assert_eq!(cached["gd1"].group_id.as_deref(), Some("g1"));
    // The direct inbox snapshot is untouched.
    assert_eq!(core.inbox.latest(), None);
}

#[tokio::test]
async fn group_inbox_names_this_device_so_whisps_it_cannot_open_stay_out() {
    let server = server();
    let root = tempfile::tempdir().expect("temp dir");
    let core = core(&server, root.path());
    core.group_inbox("g1".into())
        .await
        .expect("inbox before the device exists");
    // base64url("user-1") without padding, as in the device tests.
    let mls = root.path().join("data/accounts/dXNlci0x/mls");
    std::fs::create_dir_all(&mls).expect("mls root");
    let device_id = "00000000-0000-4000-8000-000000000001";
    std::fs::write(
        mls.join("device.json"),
        json!({ "deviceId": device_id }).to_string(),
    )
    .expect("manifest");
    core.group_inbox("g1".into()).await.expect("inbox");
    let inputs = |path: &str| -> Vec<Value> {
        server
            .requests()
            .iter()
            .filter(|request| request.path == path)
            .map(|request| request.input())
            .collect()
    };
    assert_eq!(
        inputs("/api/trpc/groups.inbox"),
        [
            json!({"groupId": "g1"}),
            json!({"groupId": "g1", "deviceId": device_id}),
        ]
    );
    assert_eq!(
        inputs("/api/trpc/groups.get"),
        [json!({"groupId": "g1"}), json!({"groupId": "g1"})]
    );
}

#[tokio::test]
async fn group_sends_journal_the_group_and_publish_through_its_conversation() {
    let server = server();
    let root = tempfile::tempdir().expect("temp dir");
    let core = core(&server, root.path());
    let capture = root.path().join("capture.mp4");
    std::fs::write(&capture, b"video").expect("capture");
    let job_id = core
        .enqueue_group_send(GroupSendRequest {
            source_path: capture.to_string_lossy().into_owned(),
            media_kind: MediaKind::Video,
            group_id: "g1".into(),
        })
        .await
        .expect("enqueue");
    let outbox = core.outbox().await.expect("outbox");
    assert_eq!(outbox[0].job_id, job_id);
    assert_eq!(outbox[0].group_id.as_deref(), Some("g1"));
    assert!(outbox[0].recipient_ids.is_empty());
    assert_eq!(
        outbox[0].status,
        OutboxStatus::Sending {
            last_error: None,
            last_failure: None,
        }
    );

    let SendStep::Compress { output_path, .. } =
        core.advance_send(job_id.clone()).await.expect("compress")
    else {
        panic!("expected a compress step");
    };
    std::fs::write(output_path, b"mp4").expect("compressed");
    for _ in 0..2 {
        assert_eq!(
            core.advance_send(job_id.clone()).await,
            Ok(SendStep::Continue)
        );
    }
    // Publish: the server resolves the group's conversation from groupId.
    core.advance_send(job_id.clone()).await.expect("publish");
    let prepare = server
        .requests()
        .into_iter()
        .find(|r| r.path == "/api/trpc/mls.prepare")
        .expect("prepare");
    let input = prepare.input();
    assert_eq!(input["groupId"], "g1");
    assert_eq!(input["draftId"], job_id.as_str());
    assert!(input.get("recipients").is_none());

    assert!(matches!(
        core.enqueue_group_send(GroupSendRequest {
            source_path: "relative.mp4".into(),
            media_kind: MediaKind::Video,
            group_id: "g1".into(),
        })
        .await,
        Err(CoreError::InvalidInput { field, .. }) if field == "source_path"
    ));
}

/// A minimal MP4: `moov/mvhd` (version 0) with timescale 1000, 2.5 s.
fn tiny_mp4() -> Vec<u8> {
    let mut mvhd = vec![0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0];
    mvhd.extend_from_slice(&1_000u32.to_be_bytes());
    mvhd.extend_from_slice(&2_500u32.to_be_bytes());
    let boxed = |kind: &[u8], payload: &[u8]| {
        let mut out = u32::try_from(payload.len() + 8)
            .expect("size")
            .to_be_bytes()
            .to_vec();
        out.extend_from_slice(kind);
        out.extend_from_slice(payload);
        out
    };
    boxed(b"moov", &boxed(b"mvhd", &mvhd))
}

#[tokio::test]
async fn opening_and_acknowledging_a_group_whisp_updates_the_group_unread_count() {
    let base = Arc::new(Mutex::new(String::new()));
    let server = {
        let base = Arc::clone(&base);
        MockServer::start(move |request| match request.path.as_str() {
            "/api/trpc/groups.list" => Response::trpc(
                json!([{"id": "g1", "name": "climbers", "memberCount": 2, "memberAvatars": [],
                        "lastMessageAt": null, "lastSentByMe": false, "unreadCount": 1}]),
                None,
            ),
            "/api/trpc/groups.get" => Response::trpc(details(), None),
            "/api/trpc/groups.inbox" => Response::trpc(
                json!([{"deliveryId": "gd1", "messageId": "gm1", "senderId": "u2",
                        "fileUrl": format!("{}/media/video", base.lock().expect("base")),
                        "mimeType": "video/mp4", "createdAt": "2024-03-01T00:00:00.000Z"}]),
                Some(json!({"values": {"0.createdAt": ["Date"]}})),
            ),
            "/api/trpc/mls.register"
            | "/api/trpc/messages.markRead"
            | "/api/trpc/messages.cleanupIfAllRead" => Response::trpc(json!({"ok": true}), None),
            "/api/trpc/mls.delivery" => Response::trpc(json!({"kind": "legacy"}), None),
            "/media/video" => Response::bytes(200, &tiny_mp4()),
            _ => Response::json(404, &Value::Null),
        })
    };
    *base.lock().expect("base") = server.base_url.clone();
    let root = tempfile::tempdir().expect("temp dir");
    let core = core(&server, root.path());
    core.groups().await.expect("groups");
    assert_eq!(core.inbox_counts().group_unread, 1);
    let recorder = Arc::new(GroupInboxRecorder::default());
    let _subscription = core
        .subscribe_group_inbox("g1".into(), Box::new(Arc::clone(&recorder)))
        .expect("subscribe");
    let items = core.group_inbox("g1".into()).await.expect("inbox");
    assert_eq!(recorder.last(), seen(&[("gd1", Some("bea"))]));

    let opened = core
        .open_whisp(items[0].delivery_id.clone())
        .await
        .expect("open");
    assert_eq!(opened.group_id.as_deref(), Some("g1"));
    assert_eq!(opened.media_kind, MediaKind::Video);
    assert_eq!(opened.duration_ms, Some(2_500));
    assert!(opened.plaintext_path.ends_with(".mp4"));

    core.acknowledge_viewed(opened.delivery_id.clone())
        .await
        .expect("acknowledge");
    assert_eq!(core.groups.latest().expect("groups")[0].unread_count, 0);
    assert_eq!(core.inbox_counts().group_unread, 0);
    assert_eq!(recorder.last(), seen(&[]));
    // A group inbox fetched before the acknowledgment never lists it again.
    assert!(
        core.group_inbox("g1".into())
            .await
            .expect("inbox")
            .is_empty()
    );
    core.release_whisp(opened.delivery_id)
        .await
        .expect("release");
}

#[tokio::test]
async fn a_groups_fetch_finishing_after_sign_out_is_not_published() {
    let (release, wait) = std::sync::mpsc::channel::<()>();
    let wait = Mutex::new(wait);
    let server = MockServer::start_concurrent(move |request| match request.path.as_str() {
        "/api/trpc/groups.list" => {
            let _ = wait.lock().expect("wait").recv();
            let (json, meta) = groups_payload();
            Response::trpc(json, Some(meta))
        }
        _ => Response::json(200, &json!({})),
    });
    let root = tempfile::tempdir().expect("temp dir");
    let core = core(&server, root.path());
    let fetch = {
        let core = Arc::clone(&core);
        tokio::spawn(async move { core.groups().await })
    };
    tokio::time::sleep(std::time::Duration::from_millis(100)).await;
    core.sign_out().await.expect("sign out");
    release.send(()).expect("release");
    assert!(matches!(
        fetch.await.expect("join"),
        Err(CoreError::AccountChanged { .. })
    ));
    assert_eq!(core.groups.latest(), None);
    assert_eq!(core.inbox_counts(), crate::InboxCounts::default());
}

#[tokio::test]
async fn an_acknowledgment_finishing_after_an_account_switch_leaves_the_new_snapshots_alone() {
    let gate = Arc::new((Mutex::new(false), std::sync::Condvar::new()));
    let marking = Arc::new(std::sync::atomic::AtomicBool::new(false));
    let base = Arc::new(Mutex::new(String::new()));
    let server = {
        let (gate, marking, base) = (Arc::clone(&gate), Arc::clone(&marking), Arc::clone(&base));
        MockServer::start_concurrent(move |request| match request.path.as_str() {
            "/api/trpc/groups.get" => Response::trpc(details(), None),
            "/api/trpc/groups.inbox" => Response::trpc(
                json!([{"deliveryId": "gd1", "messageId": "gm1", "senderId": "u2",
                        "fileUrl": format!("{}/media/photo", base.lock().expect("base")),
                        "mimeType": "image/jpeg", "createdAt": "2024-03-01T00:00:00.000Z"}]),
                Some(json!({"values": {"0.createdAt": ["Date"]}})),
            ),
            "/api/trpc/messages.markRead" => {
                marking.store(true, std::sync::atomic::Ordering::SeqCst);
                let (open, changed) = &*gate;
                let mut open = open.lock().expect("gate");
                while !*open {
                    open = changed.wait(open).expect("gate");
                }
                Response::trpc(json!({"ok": true}), None)
            }
            "/api/trpc/mls.register" => Response::trpc(json!({"ok": true}), None),
            "/api/trpc/mls.delivery" => Response::trpc(json!({"kind": "legacy"}), None),
            "/media/photo" => Response::bytes(200, b"jpeg"),
            _ => Response::json(404, &Value::Null),
        })
    };
    *base.lock().expect("base") = server.base_url.clone();
    let root = tempfile::tempdir().expect("temp dir");
    let core = core(&server, root.path());
    let items = core.group_inbox("g1".into()).await.expect("inbox");
    let opened = core
        .open_whisp(items[0].delivery_id.clone())
        .await
        .expect("open");
    let acknowledge = tokio::spawn({
        let core = Arc::clone(&core);
        async move { core.acknowledge_viewed(opened.delivery_id).await }
    });
    while !marking.load(std::sync::atomic::Ordering::SeqCst) {
        tokio::time::sleep(std::time::Duration::from_millis(5)).await;
    }
    // Another account, also in a group "g1", loads its groups meanwhile.
    core.reset_account_state();
    let theirs = vec![GroupSummary {
        id: "g1".into(),
        name: "theirs".into(),
        member_count: 2,
        member_avatars: Vec::new(),
        last_message_at: None,
        last_sent_by_me: false,
        unread_count: 3,
        last_message_id: None,
        last_media_kind: None,
        last_opened_by_all: false,
    }];
    core.groups.publish(theirs.clone());
    {
        let (open, changed) = &*gate;
        *open.lock().expect("gate") = true;
        changed.notify_all();
    }

    // The server marked it read: that still succeeds.
    acknowledge.await.expect("join").expect("acknowledge");
    assert_eq!(core.groups.latest(), Some(theirs));
    assert!(core.acknowledged.lock().expect("acknowledged").is_empty());
}

#[tokio::test]
async fn member_avatars_carry_names_from_the_server_friends_or_your_account() {
    let server = MockServer::start(|request| match request.path.as_str() {
        "/api/trpc/groups.list" => Response::trpc(
            json!([{"id": "g1", "name": "climbers", "memberCount": 4, "memberAvatars": [
                        {"userId": "user-1", "image": null},
                        {"userId": "u2", "image": null},
                        {"userId": "u7", "image": null, "name": "gil"},
                        {"userId": "u9", "image": null}],
                    "lastMessageAt": null, "lastSentByMe": false, "unreadCount": 0}]),
            None,
        ),
        _ => Response::json(404, &Value::Null),
    });
    let root = tempfile::tempdir().expect("temp dir");
    let core = core(&server, root.path());
    let rows: Vec<crate::friends::FriendRow> =
        serde_json::from_value(json!([{"id": "u2", "name": "bea", "image": null}])).expect("rows");
    core.store_friend_rows(rows).expect("rows");

    let groups = core.groups().await.expect("groups");
    let names: Vec<Option<&str>> = groups[0]
        .member_avatars
        .iter()
        .map(|avatar| avatar.name.as_deref())
        .collect();
    assert_eq!(names, [Some("augie"), Some("bea"), Some("gil"), None]);
}

#[tokio::test]
async fn group_inbox_listeners_follow_inbox_refreshes_blocks_and_leaving() {
    let unread = Arc::new(Mutex::new(json!([])));
    let server = {
        let unread = Arc::clone(&unread);
        MockServer::start(move |request| match request.path.as_str() {
            "/api/trpc/groups.get" => Response::trpc(details(), None),
            "/api/trpc/groups.inbox" => Response::trpc(
                json!([{"deliveryId": "gd1", "messageId": "gm1", "senderId": "u2",
                        "fileUrl": "/media/1", "mimeType": "image/jpeg",
                        "createdAt": "2024-03-01T00:00:00.000Z"}]),
                Some(json!({"values": {"0.createdAt": ["Date"]}})),
            ),
            "/api/trpc/messages.inbox" => {
                Response::trpc(unread.lock().expect("unread").clone(), None)
            }
            "/api/trpc/friends.list" => Response::trpc(json!([]), None),
            "/api/trpc/groups.leave" => Response::trpc(json!({"ok": true}), None),
            _ => Response::json(404, &Value::Null),
        })
    };
    let root = tempfile::tempdir().expect("temp dir");
    let core = core(&server, root.path());
    let recorder = Arc::new(GroupInboxRecorder::default());
    let _subscription = core
        .subscribe_group_inbox("g1".into(), Box::new(Arc::clone(&recorder)))
        .expect("subscribe");
    assert_eq!(recorder.last(), None, "nothing to replay before a load");
    core.group_inbox("g1".into()).await.expect("inbox");
    assert_eq!(recorder.last(), seen(&[("gd1", Some("bea"))]));

    // A push refreshes the inbox: gd1 was read elsewhere, two new whisps
    // arrived in g1 (one from a member the group details named), one in g2.
    *unread.lock().expect("unread") = json!([
        {"deliveryId": "gd3", "messageId": "gm3", "senderId": "u2", "groupId": "g1",
         "fileUrl": "/media/3", "mimeType": "image/jpeg", "createdAt": 1_709_500_000_000_i64},
        {"deliveryId": "gd4", "messageId": "gm4", "senderId": "u8", "groupId": "g1",
         "fileUrl": "/media/4", "mimeType": "image/jpeg", "createdAt": 1_709_600_000_000_i64},
        {"deliveryId": "other", "messageId": "om", "senderId": "u2", "groupId": "g2",
         "fileUrl": "/media/5", "mimeType": "image/jpeg", "createdAt": 1_709_700_000_000_i64}
    ]);
    core.refresh_inbox().await.expect("refresh");
    assert_eq!(
        recorder.last(),
        seen(&[("gd4", None), ("gd3", Some("bea"))]),
        "newest first, with member names from the last group load"
    );

    let epoch = core.account_epoch();
    core.in_account(epoch, "block", || core.forget_user("u8"))
        .expect("block");
    assert_eq!(recorder.last(), seen(&[("gd3", Some("bea"))]));

    core.leave_group("g1".into()).await.expect("leave");
    assert_eq!(recorder.last(), seen(&[]));
}

#[test]
fn subscribing_to_a_group_inbox_needs_a_group_id() {
    let server = MockServer::start(|_| Response::json(404, &Value::Null));
    let root = tempfile::tempdir().expect("temp dir");
    let core = core(&server, root.path());
    let recorder = Arc::new(GroupInboxRecorder::default());
    assert!(matches!(
        core.subscribe_group_inbox(String::new(), Box::new(recorder)),
        Err(CoreError::InvalidInput { .. })
    ));
}

#[tokio::test]
async fn a_group_whisp_shown_before_a_relaunch_stays_hidden_while_its_receipt_is_pending() {
    let base = Arc::new(Mutex::new(String::new()));
    let server = {
        let base = Arc::clone(&base);
        MockServer::start(move |request| match request.path.as_str() {
            "/api/trpc/groups.get" => Response::trpc(details(), None),
            "/api/trpc/groups.inbox" => Response::trpc(
                json!([{"deliveryId": "gd1", "messageId": "gm1", "senderId": "u2",
                        "fileUrl": format!("{}/media/photo", base.lock().expect("base")),
                        "mimeType": "image/jpeg", "createdAt": "2024-03-01T00:00:00.000Z"}]),
                Some(json!({"values": {"0.createdAt": ["Date"]}})),
            ),
            // The server never confirms the read.
            "/api/trpc/messages.markRead" => Response::trpc_error(503, "unavailable"),
            "/api/trpc/mls.register" => Response::trpc(json!({"ok": true}), None),
            "/api/trpc/mls.delivery" => Response::trpc(json!({"kind": "legacy"}), None),
            "/media/photo" => Response::bytes(200, b"jpeg"),
            _ => Response::json(404, &Value::Null),
        })
    };
    *base.lock().expect("base") = server.base_url.clone();
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    sign_in(&store);
    let core = core_at(&server, root.path(), &store);
    core.group_inbox("g1".into()).await.expect("inbox");
    core.open_whisp("gd1".into()).await.expect("open");
    assert!(core.acknowledge_viewed("gd1".into()).await.is_err());
    drop(core);

    let core = core_at(&server, root.path(), &store);
    assert!(
        core.group_inbox("g1".into())
            .await
            .expect("inbox")
            .is_empty()
    );
}

#[tokio::test]
async fn group_history_and_summary_resolve_persisted_media_kinds() {
    let server = MockServer::start(|request| match request.path.as_str() {
        "/api/trpc/groups.list" => Response::trpc(
            json!([
                {
                    "id": "g1",
                    "name": "crew",
                    "memberCount": 3,
                    "memberAvatars": [
                        {"userId": "u2", "name": "Wingus", "image": null},
                        {"userId": "u3", "name": "Swift", "image": null}
                    ],
                    "lastMessageId": "m-sent",
                    "lastMessageAt": "2027-01-01T18:00:00.000Z",
                    "lastSentByMe": true,
                    "lastOpenedByAll": true,
                    "unreadCount": 0
                }
            ]),
            Some(json!({"values": {"0.lastMessageAt": ["Date"]}})),
        ),
        "/api/trpc/groups.history" => Response::trpc(
            json!([
                {
                    "messageId": "m-sent",
                    "senderId": "user-1",
                    "senderName": "augie",
                    "senderImage": null,
                    "sentAt": "2027-01-01T18:00:00.000Z",
                    "sentByMe": true,
                    "openedByMeAt": null,
                    "openedBy": [
                        {"userId": "u2", "name": "Wingus", "openedAt": "2027-01-01T18:01:00.000Z"}
                    ],
                    "recipientCount": 2,
                    "openedByAll": false
                },
                {
                    "messageId": "m-recv",
                    "senderId": "u2",
                    "senderName": "Wingus",
                    "senderImage": null,
                    "sentAt": "2027-01-01T17:55:00.000Z",
                    "sentByMe": false,
                    "openedByMeAt": "2027-01-01T17:56:00.000Z",
                    "openedBy": [
                        {"userId": "user-1", "name": "augie", "openedAt": "2027-01-01T17:56:00.000Z"}
                    ],
                    "recipientCount": 2,
                    "openedByAll": false
                }
            ]),
            Some(json!({"values": {
                "0.sentAt": ["Date"],
                "0.openedBy.0.openedAt": ["Date"],
                "1.sentAt": ["Date"],
                "1.openedByMeAt": ["Date"],
                "1.openedBy.0.openedAt": ["Date"]
            }})),
        ),
        _ => Response::json(404, &Value::Null),
    });
    let root = tempfile::tempdir().expect("temp dir");
    let core = core(&server, root.path());
    core.remember_verified_kind("user-1", "m-sent", crate::MediaKind::Video)
        .await;
    core.remember_verified_kind("user-1", "m-recv", crate::MediaKind::Photo)
        .await;

    let groups = core.groups().await.expect("groups");
    assert_eq!(groups[0].last_message_id.as_deref(), Some("m-sent"));
    assert_eq!(groups[0].last_media_kind, Some(crate::MediaKind::Video));
    assert!(groups[0].last_opened_by_all);

    let history = core.group_history("g1".into()).await.expect("history");
    assert_eq!(history.len(), 2);
    assert_eq!(history[0].media_kind, Some(crate::MediaKind::Video));
    assert_eq!(history[0].opened_by.len(), 1);
    assert_eq!(history[0].opened_by[0].name, "Wingus");
    assert_eq!(history[1].media_kind, Some(crate::MediaKind::Photo));
    assert!(history[1].opened_by_me_at.is_some());
}
