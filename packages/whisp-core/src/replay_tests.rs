use super::*;
use crate::{
    FriendActivity,
    secure_store::tests::MemoryStore,
    test_server::{MockServer, Response, core_at, sign_in},
};
use std::sync::{
    Arc, Mutex,
    atomic::{AtomicU16, Ordering},
};

fn make_entry(id: &str, sender: &str, kind: MediaKind, opened_at: SystemTime) -> ReplayEntry {
    ReplayEntry {
        delivery_id: id.into(),
        message_id: format!("m-{id}"),
        sender_id: sender.into(),
        media_kind: kind,
        duration_ms: None,
        ciphertext_path: PathBuf::from(format!("/tmp/fake-{id}.age")),
        key: "AGE-SECRET-KEY-PQ-1FAKE".into(),
        opened_at,
    }
}

#[test]
fn groups_consecutive_opens_and_tracks_mixed_media_and_expiry() {
    let mut store = ReplayStore::default();
    let t0 = SystemTime::UNIX_EPOCH + Duration::from_secs(1_000);
    assert!(
        store
            .record(make_entry("d1", "hazel", MediaKind::Photo, t0), t0)
            .is_empty()
    );
    assert_eq!(
        store.snapshot(t0 + Duration::from_secs(10)),
        vec![ReplayableFriend {
            sender_id: "hazel".into(),
            count: 1,
            media_kind: Some(MediaKind::Photo),
            opened_at: t0,
            expires_at: t0 + REPLAY_WINDOW,
            loaded: false,
        }]
    );

    // Second open 15s later joins the same batch and marks mixed media as None.
    let t1 = t0 + Duration::from_secs(15);
    assert!(
        store
            .record(make_entry("d2", "hazel", MediaKind::Video, t1), t1)
            .is_empty()
    );
    let snap = store.snapshot(t1);
    assert_eq!(snap.len(), 1);
    assert_eq!(snap[0].count, 2);
    assert_eq!(snap[0].media_kind, None);
    assert_eq!(snap[0].opened_at, t0);
    assert_eq!(snap[0].expires_at, t0 + REPLAY_WINDOW);

    // Arming sets loaded = true while unexpired.
    let (armed, removed) = store.arm("hazel", t0 + Duration::from_secs(30));
    assert!(armed);
    assert!(removed.is_empty());
    assert!(store.snapshot(t0 + Duration::from_secs(30))[0].loaded);

    // Expiry at 120s evicts both files and returns false on arm.
    let expired = t0 + REPLAY_WINDOW;
    let (armed_late, removed_late) = store.arm("hazel", expired);
    assert!(!armed_late);
    assert_eq!(removed_late.len(), 2);
    assert!(store.snapshot(expired).is_empty());
}

#[tokio::test]
async fn caches_pq_replay_batch_authorizes_on_server_first_and_cleans_up() {
    let dir = tempfile::tempdir().expect("tempdir");
    let replay_status = Arc::new(AtomicU16::new(200));
    let replay_calls: Arc<Mutex<Vec<Value>>> = Arc::new(Mutex::new(Vec::new()));
    let mark_read_calls: Arc<Mutex<Vec<Value>>> = Arc::new(Mutex::new(Vec::new()));
    let server = {
        let replay_status = Arc::clone(&replay_status);
        let replay_calls = Arc::clone(&replay_calls);
        let mark_read_calls = Arc::clone(&mark_read_calls);
        MockServer::start(move |req| {
            let base = format!("http://{}", req.header("host").unwrap_or("127.0.0.1"));
            match req.path.as_str() {
                "/api/trpc/messages.inbox" => Response::trpc(
                    json!([
                        {
                            "deliveryId": "d1",
                            "messageId": "m1",
                            "senderId": "hazel",
                            "groupId": null,
                            "fileUrl": format!("{base}/media/1"),
                            "mimeType": "image/jpeg",
                            "thumbhash": null,
                            "createdAt": "2026-01-01T00:00:00.000Z",
                            "allowReplays": true
                        },
                        {
                            "deliveryId": "d2",
                            "messageId": "m2",
                            "senderId": "hazel",
                            "groupId": null,
                            "fileUrl": format!("{base}/media/2"),
                            "mimeType": "image/jpeg",
                            "thumbhash": null,
                            "createdAt": "2026-01-01T00:00:05.000Z",
                            "allowReplays": true
                        },
                        {
                            "deliveryId": "d-no",
                            "messageId": "m3",
                            "senderId": "noah",
                            "groupId": null,
                            "fileUrl": format!("{base}/media/3"),
                            "mimeType": "image/jpeg",
                            "thumbhash": null,
                            "createdAt": "2026-01-01T00:00:10.000Z",
                            "allowReplays": false
                        }
                    ]),
                    Some(json!({"values": {
                        "0.createdAt": ["Date"],
                        "1.createdAt": ["Date"],
                        "2.createdAt": ["Date"]
                    }})),
                ),
                "/api/trpc/friends.list" => Response::trpc(
                    json!([
                        {
                            "id": "hazel",
                            "name": "Hazel",
                            "image": null,
                            "streak": 0,
                            "shouldShowStreak": false,
                            "partnerLastActivityTimestamp": "2026-01-01T00:00:05.000Z",
                            "lastMimeType": "image/jpeg",
                            "lastReceivedReplayed": false
                        },
                        {
                            "id": "noah",
                            "name": "Noah",
                            "image": null,
                            "streak": 0,
                            "shouldShowStreak": false,
                            "partnerLastActivityTimestamp": "2026-01-01T00:00:10.000Z",
                            "lastMimeType": "image/jpeg",
                            "lastReceivedReplayed": false
                        }
                    ]),
                    Some(json!({"values": {
                        "0.partnerLastActivityTimestamp": ["Date"],
                        "1.partnerLastActivityTimestamp": ["Date"]
                    }})),
                ),
                "/api/trpc/mls.register"
                | "/api/trpc/mls.claimView"
                | "/api/trpc/messages.cleanupIfAllRead" => {
                    Response::trpc(json!({"ok": true, "claimed": true}), None)
                }
                "/api/trpc/mls.delivery" => Response::trpc(json!({"kind": "legacy"}), None),
                "/api/trpc/messages.markRead" => {
                    if let Ok(body) = serde_json::from_slice::<Value>(&req.body) {
                        mark_read_calls.lock().expect("lock").push(body);
                    }
                    Response::trpc(json!({"ok": true}), None)
                }
                "/api/trpc/messages.replay" => {
                    if let Ok(body) = serde_json::from_slice::<Value>(&req.body) {
                        replay_calls.lock().expect("lock").push(body);
                    }
                    let status = replay_status.load(Ordering::SeqCst);
                    if status == 200 {
                        Response::trpc(json!({"ok": true, "replayedAt": 1767225660000_i64}), None)
                    } else {
                        Response::json(
                            status,
                            &json!({"error": {"json": {"message": "denied", "data": {"httpStatus": status}}}}),
                        )
                    }
                }
                "/media/1" => Response::bytes(200, b"photo-one-bytes"),
                "/media/2" => Response::bytes(200, b"photo-two-bytes"),
                "/media/3" => Response::bytes(200, b"photo-three-bytes"),
                _ => Response::json(404, &Value::Null),
            }
        })
    };

    let store = MemoryStore::default();
    sign_in(&store);
    let core = core_at(&server, dir.path(), &store);
    core.restore_session().await.expect("restore");
    core.friends().await.expect("friends");
    core.refresh_inbox().await.expect("inbox");

    // View and release d1, d2 (allowReplays = true) and d-no (allowReplays = false).
    for id in ["d1", "d2", "d-no"] {
        let opened = core.open_whisp(id.into()).await.expect("open");
        core.confirm_unviewed(id.into()).await.expect("claim");
        core.acknowledge_viewed(id.into()).await.expect("ack");
        core.release_whisp(id.into()).await.expect("release");
        assert!(!Path::new(&opened.plaintext_path).exists());
    }

    // Only Hazel is replayable (count = 2); Noah's allowReplays = false was never cached.
    let replayable = core.replayable_friends();
    assert_eq!(replayable.len(), 1);
    assert_eq!(replayable[0].sender_id, "hazel");
    assert_eq!(replayable[0].count, 2);
    assert_eq!(replayable[0].media_kind, Some(MediaKind::Photo));
    assert!(!replayable[0].loaded);

    // Ciphertext files on disk are PQ age encrypted, never plaintext.
    let replay_files: Vec<PathBuf> = fs::read_dir(core.config.replay_dir())
        .expect("replay_dir")
        .map(|entry| entry.expect("entry").path())
        .collect();
    assert_eq!(replay_files.len(), 2);
    for path in &replay_files {
        let bytes = fs::read(path).expect("read age file");
        assert!(bytes.starts_with(b"age-encryption.org/v1"));
        assert!(!bytes.windows(10).any(|w| w == b"photo-one-"));
    }

    // Transient 500 leaves batch intact for retry.
    assert!(core.arm_replay("hazel".into()).expect("arm"));
    replay_status.store(500, Ordering::SeqCst);
    assert!(core.open_replay("hazel".into()).await.is_err());
    assert_eq!(core.replayable_friends().len(), 1);

    // Server 200 authorizes batch, decrypts both, deletes .age files, and marks friend replayed.
    replay_status.store(200, Ordering::SeqCst);
    let mark_reads_before = mark_read_calls.lock().expect("lock").len();
    let replayed = core.open_replay("hazel".into()).await.expect("open replay");
    assert_eq!(replayed.len(), 2);
    assert_eq!(
        fs::read(&replayed[0].plaintext_path).expect("r1"),
        b"photo-one-bytes"
    );
    assert_eq!(
        fs::read(&replayed[1].plaintext_path).expect("r2"),
        b"photo-two-bytes"
    );
    assert!(core.replayable_friends().is_empty());
    for path in &replay_files {
        assert!(!path.exists(), "encrypted replay file must be deleted");
    }

    // Friends list immediately reflects replayed = true for Hazel.
    let friends = core.friends.latest().expect("friends");
    let hazel = friends.iter().find(|f| f.id == "hazel").expect("hazel");
    assert!(matches!(
        hazel.activity,
        Some(FriendActivity::Received {
            unread: false,
            replayed: true,
            ..
        })
    ));

    // Releasing the replay views deletes plaintexts without re-calling markRead or re-caching.
    for item in &replayed {
        core.release_whisp(item.delivery_id.clone())
            .await
            .expect("release replay");
        assert!(!Path::new(&item.plaintext_path).exists());
    }
    assert_eq!(
        mark_read_calls.lock().expect("lock").len(),
        mark_reads_before
    );
    assert!(core.replayable_friends().is_empty());
}

#[tokio::test]
async fn permanent_server_rejection_evicts_replay_cache_and_purge_cleans_orphans() {
    let dir = tempfile::tempdir().expect("tempdir");
    let server = MockServer::start(move |req| {
        let base = format!("http://{}", req.header("host").unwrap_or("127.0.0.1"));
        match req.path.as_str() {
            "/api/trpc/messages.inbox" => Response::trpc(
                json!([{
                    "deliveryId": "d1",
                    "messageId": "m1",
                    "senderId": "hazel",
                    "groupId": null,
                    "fileUrl": format!("{base}/media/1"),
                    "mimeType": "image/jpeg",
                    "thumbhash": null,
                    "createdAt": "2026-01-01T00:00:00.000Z",
                    "allowReplays": true
                }]),
                Some(json!({"values": {"0.createdAt": ["Date"]}})),
            ),
            "/api/trpc/friends.list" => Response::trpc(json!([]), None),
            "/api/trpc/mls.register"
            | "/api/trpc/mls.claimView"
            | "/api/trpc/messages.markRead"
            | "/api/trpc/messages.cleanupIfAllRead" => {
                Response::trpc(json!({"ok": true, "claimed": true}), None)
            }
            "/api/trpc/mls.delivery" => Response::trpc(json!({"kind": "legacy"}), None),
            "/api/trpc/messages.replay" => Response::json(
                403,
                &json!({"error": {"json": {"message": "This friend has replays turned off.", "data": {"httpStatus": 403}}}}),
            ),
            "/media/1" => Response::bytes(200, b"secret-bytes"),
            _ => Response::json(404, &Value::Null),
        }
    });

    let store = MemoryStore::default();
    sign_in(&store);
    let core = core_at(&server, dir.path(), &store);
    core.restore_session().await.expect("restore");
    core.refresh_inbox().await.expect("inbox");

    core.open_whisp("d1".into()).await.expect("open");
    core.confirm_unviewed("d1".into()).await.expect("claim");
    core.acknowledge_viewed("d1".into()).await.expect("ack");
    core.release_whisp("d1".into()).await.expect("release");
    assert_eq!(core.replayable_friends().len(), 1);

    // An orphaned .age file from a previous crash is swept by purge_plaintext while active stays.
    let orphan = core.config.replay_dir().join("orphan.age");
    fs::write(&orphan, b"stale").expect("write orphan");
    core.purge_plaintext().expect("purge");
    assert!(!orphan.exists());
    assert_eq!(core.replayable_friends().len(), 1);

    // Server 403 evicts the batch and deletes its encrypted file.
    assert!(core.open_replay("hazel".into()).await.is_err());
    assert!(core.replayable_friends().is_empty());
    assert_eq!(
        fs::read_dir(core.config.replay_dir()).expect("dir").count(),
        0
    );
}
