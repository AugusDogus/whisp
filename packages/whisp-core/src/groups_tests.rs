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
                    image_url: None
                },
                GroupMemberAvatar {
                    user_id: "u2".into(),
                    image_url: Some("https://cdn/2".into())
                },
            ],
            last_message_at: Some(crate::timestamp::system_time(1_709_251_200_000)),
            last_sent_by_me: true,
            unread_count: 2,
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
    assert_eq!(outbox[0].status, OutboxStatus::Sending { last_error: None });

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
