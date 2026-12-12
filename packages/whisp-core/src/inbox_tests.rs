use super::*;
use crate::{
    InboxListener,
    secure_store::tests::MemoryStore,
    test_server::{MockServer, Response, core_at, sign_in},
};
use std::sync::{Arc, Mutex};

const CONVERSATION: &str = "7d444840-9dc0-41b2-9b0a-9e1b8a0f5d11";
const MESSAGE: &str = "0b7c7e9a-4b1e-4bb4-9d0c-2f8f1c8c6a01";
const LEGACY_MESSAGE: &str = "5f1d2c3b-aaaa-4bb4-9d0c-2f8f1c8c6a02";

struct Snapshots(Mutex<Vec<Vec<InboxItem>>>);
impl InboxListener for Arc<Snapshots> {
    fn on_inbox_changed(&self, items: Vec<InboxItem>) {
        self.0.lock().expect("snapshots").push(items);
    }
}

/// Server state for one inbox: an encrypted direct whisp (d-mls), a legacy
/// plaintext photo (d-legacy), and a group whisp (d-group).
struct Server {
    server: MockServer,
    media: Arc<Mutex<Vec<u8>>>,
    authorization: Arc<Mutex<Value>>,
}

fn server() -> Server {
    let media = Arc::new(Mutex::new(Vec::new()));
    let authorization = Arc::new(Mutex::new(json!({
        "kind": "mls", "messageId": MESSAGE, "conversationId": CONVERSATION, "groupId": null
    })));
    let server = {
        let media = Arc::clone(&media);
        let authorization = Arc::clone(&authorization);
        MockServer::start(move |request| match request.path.as_str() {
            "/api/trpc/messages.inbox" => Response::trpc(
                json!([
                    {"deliveryId": "d-legacy", "messageId": LEGACY_MESSAGE, "senderId": "u3",
                     "groupId": null, "fileUrl": "/media/legacy", "mimeType": "image/jpeg",
                     "thumbhash": null, "createdAt": "2024-01-01T00:00:00.000Z"},
                    {"deliveryId": "d-mls", "messageId": MESSAGE, "senderId": "u2",
                     "groupId": null, "fileUrl": "/media/mls", "mimeType": ENCRYPTED_MIME,
                     "thumbhash": null, "createdAt": "2024-02-29T12:34:56.789Z",
                     "conversationId": CONVERSATION},
                    {"deliveryId": "d-group", "messageId": "m-group", "senderId": "u2",
                     "groupId": "g1", "fileUrl": "/media/group", "mimeType": ENCRYPTED_MIME,
                     "thumbhash": null, "createdAt": "2024-03-01T00:00:00.000Z"}
                ]),
                Some(json!({"values": {
                    "0.createdAt": ["Date"], "1.createdAt": ["Date"], "2.createdAt": ["Date"],
                    "0.groupId": ["undefined"], "1.groupId": ["undefined"],
                    "0.thumbhash": ["undefined"], "1.thumbhash": ["undefined"], "2.thumbhash": ["undefined"]
                }})),
            ),
            "/api/trpc/friends.list" => Response::trpc(
                json!([{"id": "u2", "name": "bea", "image": null, "streak": 0, "shouldShowStreak": false}]),
                None,
            ),
            "/api/trpc/mls.register"
            | "/api/trpc/messages.markRead"
            | "/api/trpc/messages.cleanupIfAllRead" => Response::trpc(json!({"ok": true}), None),
            "/api/trpc/mls.delivery" => {
                if request.input()["deliveryId"] == "d-legacy" {
                    Response::trpc(json!({"kind": "legacy"}), None)
                } else if *authorization.lock().expect("authorization") == json!("viewed") {
                    // Another of the account's devices viewed it.
                    Response::json(
                        412,
                        &json!({"error": {"json": {"message": "This whisp has already been viewed on your account.",
                            "data": {"httpStatus": 412, "reason": "already_viewed"}}}}),
                    )
                } else {
                    Response::trpc(authorization.lock().expect("authorization").clone(), None)
                }
            }
            "/media/legacy" => Response::bytes(200, b"legacy jpeg"),
            "/media/mls" => Response::bytes(200, &media.lock().expect("media")),
            _ => Response::json(404, &Value::Null),
        })
    };
    Server {
        server,
        media,
        authorization,
    }
}

/// A core whose inbox rows point their media at the mock server.
async fn signed_in_core(server: &Server, root: &std::path::Path) -> (Arc<WhispCore>, MemoryStore) {
    let store = MemoryStore::default();
    sign_in(&store);
    let core = core_at(&server.server, root, &store);
    core.refresh_inbox().await.expect("refresh");
    let base = server.server.base_url.clone();
    for delivery in core.deliveries.lock().expect("deliveries").values_mut() {
        delivery.file_url = format!("{base}{}", delivery.file_url);
    }
    (core, store)
}

/// Stores an authenticated descriptor for MESSAGE in the conversation record,
/// as `whisp_mls` sync would after authenticating the sender's application.
async fn store_descriptor(core: &WhispCore, key: &str, sender: &str) -> Device {
    let session = core.active_session().await.expect("session");
    let device = core
        .device(&session, DeviceAccess::CreateIfMissing)
        .await
        .expect("device");
    let record = json!({
        "current": {
            "snapshot": "",
            "cursor": 1,
            "members": [{"deviceId": device.device_id, "userId": "user-1", "signatureKey": "k"}],
            "descriptors": {MESSAGE: {
                "version": 1, "messageId": MESSAGE, "senderId": sender, "groupId": null,
                "key": key, "mimeType": "image/jpeg"
            }}
        },
        "pending": null
    });
    let sealed =
        whisp_mls::seal_local(record.to_string(), device.storage_key.clone()).expect("seal record");
    fs::write(
        device
            .root
            .join(format!("conversations/{CONVERSATION}.age")),
        whisp_mls::encode_base64(sealed),
    )
    .expect("write record");
    device
}

fn ciphertext_for(root: &std::path::Path, plaintext: &[u8]) -> (Vec<u8>, String) {
    let input = root.join("plain.jpg");
    let output = root.join("cipher.age");
    fs::write(&input, plaintext).expect("plaintext");
    let key = whisp_mls::encrypt_attachment_sync(
        input.to_string_lossy().into_owned(),
        output.to_string_lossy().into_owned(),
    )
    .expect("encrypt");
    let bytes = fs::read(&output).expect("ciphertext");
    fs::remove_file(input).expect("cleanup");
    fs::remove_file(output).expect("cleanup");
    (bytes, key)
}

fn paths(server: &MockServer, path: &str) -> Vec<Value> {
    server
        .requests()
        .into_iter()
        .filter(|r| r.path == path)
        .map(|r| r.input())
        .collect()
}

#[tokio::test]
async fn refresh_inbox_lists_direct_whisps_newest_first() {
    let server = server();
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    sign_in(&store);
    let core = core_at(&server.server, root.path(), &store);
    let snapshots = Arc::new(Snapshots(Mutex::new(Vec::new())));
    let _subscription = core.subscribe_inbox(Box::new(Arc::clone(&snapshots)));
    let items = core.refresh_inbox().await.expect("refresh");
    assert_eq!(
        items,
        [
            InboxItem {
                delivery_id: "d-mls".into(),
                message_id: MESSAGE.into(),
                sender_id: "u2".into(),
                sender_name: Some("bea".into()),
                received_at: crate::timestamp::system_time(1_709_210_096_789),
                // No identity or descriptor on this device yet.
                media_kind: None,
                group_id: None,
            },
            InboxItem {
                delivery_id: "d-legacy".into(),
                message_id: LEGACY_MESSAGE.into(),
                sender_id: "u3".into(),
                sender_name: None,
                received_at: crate::timestamp::system_time(1_704_067_200_000),
                media_kind: Some(MediaKind::Photo),
                group_id: None,
            },
        ]
    );
    assert_eq!(snapshots.0.lock().expect("snapshots").last(), Some(&items));
}

#[tokio::test]
async fn refresh_inbox_verifies_media_kinds_from_local_descriptors() {
    let server = server();
    let root = tempfile::tempdir().expect("temp dir");
    let (core, _store) = signed_in_core(&server, root.path()).await;
    store_descriptor(&core, "AGE-SECRET-KEY-UNUSED", "u2").await;
    let items = core.refresh_inbox().await.expect("refresh");
    assert_eq!(items[0].media_kind, Some(MediaKind::Photo));
}

/// The disk is full when a shown whisp is acknowledged: its receipt cannot be
/// written, yet it must never open again, and the server is told at once.
#[cfg(unix)]
#[tokio::test]
async fn a_shown_whisp_whose_receipt_cannot_be_saved_never_opens_again() {
    use std::os::unix::fs::PermissionsExt;
    let server = server();
    let root = tempfile::tempdir().expect("temp dir");
    let (core, _store) = signed_in_core(&server, root.path()).await;
    let (ciphertext, key) = ciphertext_for(root.path(), b"secret jpeg");
    *server.media.lock().expect("media") = ciphertext;
    store_descriptor(&core, &key, "u2").await;
    core.open_whisp("d-mls".into()).await.expect("open");

    let receipts = crate::device::AccountPaths::new(&core.config.app_data_dir, "user-1").receipts;
    let parent = receipts.parent().expect("account dir").to_path_buf();
    fs::create_dir_all(&parent).expect("account dir");
    let _ = fs::remove_dir_all(&receipts);
    fs::set_permissions(&parent, fs::Permissions::from_mode(0o555)).expect("read-only");
    let acknowledged = core.acknowledge_viewed("d-mls".into()).await;
    fs::set_permissions(&parent, fs::Permissions::from_mode(0o755)).expect("writable");
    assert!(matches!(acknowledged, Err(CoreError::Storage { .. })));
    assert_eq!(
        paths(&server.server, "/api/trpc/messages.markRead"),
        [json!({"deliveryId": "d-mls"})],
        "the server learns it was viewed without waiting for a receipt"
    );

    core.release_whisp("d-mls".into()).await.expect("release");
    assert!(matches!(
        core.open_whisp("d-mls".into()).await,
        Err(CoreError::Server {
            failure: Some(crate::FailureReason::AlreadyViewed),
            ..
        })
    ));
}

#[tokio::test]
async fn a_whisp_opened_ahead_is_confirmed_unviewed_before_it_shows() {
    let server = server();
    let root = tempfile::tempdir().expect("temp dir");
    let (core, _store) = signed_in_core(&server, root.path()).await;
    let (ciphertext, key) = ciphertext_for(root.path(), b"secret jpeg");
    *server.media.lock().expect("media") = ciphertext;
    store_descriptor(&core, &key, "u2").await;
    let opened = core.open_whisp("d-mls".into()).await.expect("open");

    core.confirm_unviewed("d-mls".into())
        .await
        .expect("still unviewed");

    // Another device of the account views it before this one shows it.
    *server.authorization.lock().expect("authorization") = json!("viewed");
    assert!(matches!(
        core.confirm_unviewed("d-mls".into()).await,
        Err(CoreError::Server {
            failure: Some(crate::FailureReason::AlreadyViewed),
            ..
        })
    ));
    assert!(
        !std::path::Path::new(&opened.plaintext_path).exists(),
        "a whisp viewed elsewhere is deleted, never shown"
    );
}

#[tokio::test]
async fn an_encrypted_whisp_decrypts_and_is_read_only_after_acknowledgment() {
    let server = server();
    let root = tempfile::tempdir().expect("temp dir");
    let (core, _store) = signed_in_core(&server, root.path()).await;
    let (ciphertext, key) = ciphertext_for(root.path(), b"secret jpeg");
    *server.media.lock().expect("media") = ciphertext;
    let device = store_descriptor(&core, &key, "u2").await;

    let opened = core.open_whisp("d-mls".into()).await.expect("open");
    assert_eq!(opened.media_kind, MediaKind::Photo);
    assert_eq!(opened.sender_id, "u2");
    assert!(opened.plaintext_path.ends_with(".jpg"));
    assert!(
        opened
            .plaintext_path
            .starts_with(&*root.path().join("cache/whisp-plaintext").to_string_lossy())
    );
    assert_eq!(
        fs::read(&opened.plaintext_path).expect("plaintext"),
        b"secret jpeg"
    );
    assert_eq!(
        paths(&server.server, "/api/trpc/mls.delivery"),
        [json!({"deviceId": device.device_id, "deliveryId": "d-mls"})]
    );
    assert!(paths(&server.server, "/api/trpc/messages.markRead").is_empty());
    assert_eq!(
        fs::read_dir(root.path().join("cache/whisp-ciphertext"))
            .expect("list")
            .count(),
        0,
        "ciphertext removed after decryption"
    );
    // A crash sweep must not delete what the viewer shows.
    core.purge_plaintext().expect("purge");
    assert!(std::path::Path::new(&opened.plaintext_path).exists());

    core.acknowledge_viewed("d-mls".into())
        .await
        .expect("acknowledge");
    core.acknowledge_viewed("d-mls".into())
        .await
        .expect("idempotent");
    assert_eq!(
        paths(&server.server, "/api/trpc/messages.markRead"),
        [json!({"deliveryId": "d-mls"})]
    );
    let config = core.mls_config(&core.active_session().await.expect("session"), &device);
    assert!(
        whisp_mls::read_native_descriptor(config, CONVERSATION.into(), MESSAGE.into())
            .await
            .expect("descriptor lookup")
            .is_none(),
        "consumed media key is retired"
    );
    assert!(
        core.inbox
            .latest()
            .expect("snapshot")
            .iter()
            .all(|item| item.delivery_id != "d-mls")
    );

    core.release_whisp("d-mls".into()).await.expect("release");
    core.release_whisp("d-mls".into())
        .await
        .expect("idempotent");
    assert!(!std::path::Path::new(&opened.plaintext_path).exists());
    assert_eq!(
        paths(&server.server, "/api/trpc/messages.cleanupIfAllRead"),
        [json!({"messageId": MESSAGE})]
    );
}

#[tokio::test]
async fn releasing_without_acknowledgment_keeps_the_whisp_unread() {
    let server = server();
    let root = tempfile::tempdir().expect("temp dir");
    let (core, _store) = signed_in_core(&server, root.path()).await;
    let opened = core
        .open_whisp("d-legacy".into())
        .await
        .expect("open legacy");
    assert_eq!(
        fs::read(&opened.plaintext_path).expect("plaintext"),
        b"legacy jpeg"
    );
    core.release_whisp("d-legacy".into())
        .await
        .expect("release");
    assert!(!std::path::Path::new(&opened.plaintext_path).exists());
    assert!(paths(&server.server, "/api/trpc/messages.markRead").is_empty());
    assert!(paths(&server.server, "/api/trpc/messages.cleanupIfAllRead").is_empty());
}

#[tokio::test]
async fn mismatched_deliveries_and_descriptors_fail_closed() {
    let server = server();
    let root = tempfile::tempdir().expect("temp dir");
    let (core, _store) = signed_in_core(&server, root.path()).await;
    let (ciphertext, key) = ciphertext_for(root.path(), b"secret jpeg");
    *server.media.lock().expect("media") = ciphertext;
    // The descriptor claims a different sender than the delivery.
    store_descriptor(&core, &key, "u3").await;
    assert!(matches!(
        core.open_whisp("d-mls".into()).await,
        Err(CoreError::ProtocolFailure { .. })
    ));
    // The server authorizes a different message.
    *server.authorization.lock().expect("authorization") = json!({"kind": "mls", "messageId": LEGACY_MESSAGE, "conversationId": CONVERSATION, "groupId": null});
    assert!(matches!(
        core.open_whisp("d-mls".into()).await,
        Err(CoreError::ProtocolFailure { .. })
    ));
    // An encrypted whisp without MLS delivery keys is never opened as legacy.
    *server.authorization.lock().expect("authorization") = json!({"kind": "legacy"});
    assert!(matches!(
        core.open_whisp("d-mls".into()).await,
        Err(CoreError::ProtocolFailure { .. })
    ));
    assert!(paths(&server.server, "/api/trpc/messages.markRead").is_empty());
    let plaintext = root.path().join("cache/whisp-plaintext");
    assert_eq!(fs::read_dir(plaintext).map(|d| d.count()).unwrap_or(0), 0);
    assert!(matches!(
        core.open_whisp("unknown".into()).await,
        Err(CoreError::NotFound { .. })
    ));
}

fn plaintext_files(root: &std::path::Path) -> usize {
    fs::read_dir(root.join("cache/whisp-plaintext"))
        .map(|d| d.count())
        .unwrap_or(0)
}

#[tokio::test]
async fn an_inbox_fetched_before_sign_out_is_never_published_after_it() {
    let slot: Arc<Mutex<Option<Arc<WhispCore>>>> = Arc::new(Mutex::new(None));
    let store = MemoryStore::default();
    sign_in(&store);
    let server = {
        let slot = Arc::clone(&slot);
        let store = store.clone();
        MockServer::start(move |request| {
            if request.path == "/api/trpc/messages.inbox" {
                // Sign-out completes while the inbox request is in flight.
                store.values.lock().expect("values").clear();
                if let Some(core) = slot.lock().expect("slot").as_ref() {
                    core.signed_out();
                }
            }
            match request.path.as_str() {
                "/api/trpc/messages.inbox" => Response::trpc(
                    json!([{"deliveryId": "d-legacy", "messageId": LEGACY_MESSAGE, "senderId": "u3",
                            "groupId": null, "fileUrl": "/media/legacy", "mimeType": "image/jpeg",
                            "createdAt": "2024-01-01T00:00:00.000Z"}]),
                    Some(json!({"values": {"0.createdAt": ["Date"]}})),
                ),
                "/api/trpc/friends.list" => Response::trpc(json!([]), None),
                _ => Response::json(404, &Value::Null),
            }
        })
    };
    let root = tempfile::tempdir().expect("temp dir");
    let core = core_at(&server, root.path(), &store);
    *slot.lock().expect("slot") = Some(Arc::clone(&core));
    core.inbox.publish(Vec::new());
    assert!(matches!(
        core.refresh_inbox().await,
        Err(CoreError::AccountChanged { .. })
    ));
    assert_eq!(core.inbox.latest(), Some(Vec::new()));
    assert!(core.deliveries.lock().expect("deliveries").is_empty());
    slot.lock().expect("slot").take();
}

#[tokio::test]
async fn opened_plaintext_does_not_outlive_its_account() {
    let server = server();
    let root = tempfile::tempdir().expect("temp dir");
    let (core, store) = signed_in_core(&server, root.path()).await;
    let opened = core.open_whisp("d-legacy".into()).await.expect("open");
    assert!(std::path::Path::new(&opened.plaintext_path).exists());

    // Another account's session replaces this one: the cached whisp is not served.
    let mut other = crate::session::tests::session("better-auth.session_token", None);
    other.account.id = "user-2".into();
    store.values.lock().expect("values").insert(
        crate::secure_store::keys::SESSION.into(),
        serde_json::to_vec(&other).expect("encode"),
    );
    let reopened = core.open_whisp("d-legacy".into()).await.expect("reopen");
    assert_ne!(reopened.plaintext_path, opened.plaintext_path);
    assert!(!std::path::Path::new(&opened.plaintext_path).exists());

    // Sign-out removes every opened plaintext.
    core.sign_out().await.expect("sign out");
    assert!(!std::path::Path::new(&reopened.plaintext_path).exists());
    assert!(core.opened.lock().expect("opened").is_empty());
    assert_eq!(
        core.open_whisp("d-legacy".into()).await,
        Err(CoreError::NotSignedIn)
    );
}

#[tokio::test]
async fn concurrent_opens_share_one_plaintext() {
    let server = server();
    let root = tempfile::tempdir().expect("temp dir");
    let (core, _store) = signed_in_core(&server, root.path()).await;
    let (first, second) = tokio::join!(
        core.open_whisp("d-legacy".into()),
        core.open_whisp("d-legacy".into())
    );
    let (first, second) = (first.expect("first"), second.expect("second"));
    assert_eq!(first, second);
    assert_eq!(plaintext_files(root.path()), 1);
    core.release_whisp("d-legacy".into())
        .await
        .expect("release");
    assert_eq!(plaintext_files(root.path()), 0);
}

#[tokio::test]
async fn release_waits_for_an_in_flight_acknowledgment_before_cleanup() {
    let server = MockServer::start(|request| match request.path.as_str() {
        "/api/trpc/messages.inbox" => Response::trpc(
            json!([{"deliveryId": "d-legacy", "messageId": LEGACY_MESSAGE, "senderId": "u3",
                    "groupId": null, "fileUrl": "/media/legacy", "mimeType": "image/jpeg",
                    "createdAt": "2024-01-01T00:00:00.000Z"}]),
            Some(json!({"values": {"0.createdAt": ["Date"]}})),
        ),
        "/api/trpc/friends.list" => Response::trpc(json!([]), None),
        "/api/trpc/mls.delivery" => Response::trpc(json!({"kind": "legacy"}), None),
        "/api/trpc/messages.markRead" => {
            std::thread::sleep(std::time::Duration::from_millis(300));
            Response::trpc(json!({"ok": true}), None)
        }
        "/api/trpc/mls.register" | "/api/trpc/messages.cleanupIfAllRead" => {
            Response::trpc(json!({"ok": true}), None)
        }
        "/media/legacy" => Response::bytes(200, b"legacy jpeg"),
        _ => Response::json(404, &Value::Null),
    });
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    sign_in(&store);
    let core = core_at(&server, root.path(), &store);
    core.refresh_inbox().await.expect("refresh");
    for delivery in core.deliveries.lock().expect("deliveries").values_mut() {
        delivery.file_url = format!("{}{}", server.base_url, delivery.file_url);
    }
    core.open_whisp("d-legacy".into()).await.expect("open");
    let (acknowledged, released) =
        tokio::join!(core.acknowledge_viewed("d-legacy".into()), async {
            tokio::time::sleep(std::time::Duration::from_millis(100)).await;
            core.release_whisp("d-legacy".into()).await
        });
    acknowledged.expect("acknowledge");
    released.expect("release");
    assert_eq!(
        paths(&server, "/api/trpc/messages.cleanupIfAllRead"),
        [json!({"messageId": LEGACY_MESSAGE})]
    );
}

#[tokio::test]
async fn a_refresh_started_before_acknowledgment_does_not_republish_the_viewed_whisp() {
    // Closed after the first inbox fetch: later fetches wait until reopened.
    let gate = Arc::new((Mutex::new(true), std::sync::Condvar::new()));
    let fetches = Arc::new(std::sync::atomic::AtomicUsize::new(0));
    let read = Arc::new(std::sync::atomic::AtomicBool::new(false));
    let server = {
        let gate = Arc::clone(&gate);
        let fetches = Arc::clone(&fetches);
        let read = Arc::clone(&read);
        MockServer::start_concurrent(move |request| match request.path.as_str() {
            "/api/trpc/messages.inbox" => {
                fetches.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
                // The server reads its unread set when the request arrives.
                let unread = !read.load(std::sync::atomic::Ordering::SeqCst);
                let (open, changed) = &*gate;
                let mut open = open.lock().expect("gate");
                while !*open {
                    open = changed.wait(open).expect("gate");
                }
                drop(open);
                if unread {
                    Response::trpc(
                        json!([{"deliveryId": "d-legacy", "messageId": LEGACY_MESSAGE, "senderId": "u3",
                                "groupId": null, "fileUrl": "/media/legacy", "mimeType": "image/jpeg",
                                "createdAt": "2024-01-01T00:00:00.000Z"}]),
                        Some(json!({"values": {"0.createdAt": ["Date"]}})),
                    )
                } else {
                    Response::trpc(json!([]), None)
                }
            }
            "/api/trpc/friends.list" => Response::trpc(json!([]), None),
            "/api/trpc/mls.delivery" => Response::trpc(json!({"kind": "legacy"}), None),
            "/api/trpc/messages.markRead" => {
                read.store(true, std::sync::atomic::Ordering::SeqCst);
                Response::trpc(json!({"ok": true}), None)
            }
            "/api/trpc/mls.register" => Response::trpc(json!({"ok": true}), None),
            "/media/legacy" => Response::bytes(200, b"legacy jpeg"),
            _ => Response::json(404, &Value::Null),
        })
    };
    let set_gate = |value: bool| {
        let (open, changed) = &*gate;
        *open.lock().expect("gate") = value;
        changed.notify_all();
    };
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    sign_in(&store);
    let core = core_at(&server, root.path(), &store);
    core.refresh_inbox().await.expect("refresh");
    for delivery in core.deliveries.lock().expect("deliveries").values_mut() {
        delivery.file_url = format!("{}{}", server.base_url, delivery.file_url);
    }
    core.open_whisp("d-legacy".into()).await.expect("open");

    // A refresh fetches the inbox (still listing d-legacy) before the
    // acknowledgment, and publishes after it.
    set_gate(false);
    let stale = tokio::spawn({
        let core = Arc::clone(&core);
        async move { core.refresh_inbox().await }
    });
    while fetches.load(std::sync::atomic::Ordering::SeqCst) < 2 {
        tokio::time::sleep(std::time::Duration::from_millis(5)).await;
    }
    core.acknowledge_viewed("d-legacy".into())
        .await
        .expect("acknowledge");
    assert_eq!(core.inbox.latest(), Some(Vec::new()));
    set_gate(true);
    let items = stale.await.expect("join").expect("stale refresh");

    assert!(items.is_empty(), "{items:?}");
    assert_eq!(core.inbox.latest(), Some(Vec::new()));
    assert!(core.cached_delivery("d-legacy").expect("cache").is_none());

    // The stale listing cannot retire the acknowledgment; a refresh fetched
    // after it, no longer listing the delivery, does, so the set stays small.
    assert!(core.acknowledged.lock().expect("ack").contains("d-legacy"));
    core.refresh_inbox().await.expect("fresh refresh");
    assert!(core.acknowledged.lock().expect("ack").is_empty());
}

#[test]
fn acknowledgments_are_retired_only_by_listings_fetched_after_them() {
    let mut acknowledged = Acknowledged::default();
    let before = acknowledged.mark();
    acknowledged.insert("read".into());
    acknowledged.insert("lagging".into());
    // A listing fetched before the acknowledgments retires nothing.
    acknowledged.retire_unlisted(before, |_| false);
    assert!(acknowledged.contains("read") && acknowledged.contains("lagging"));
    // A later listing retires what it no longer lists; a lagging server that
    // still lists one keeps it filtered.
    let after = acknowledged.mark();
    acknowledged.retire_unlisted(after, |id| id == "lagging");
    assert!(!acknowledged.contains("read"));
    assert!(acknowledged.contains("lagging"));
    acknowledged.insert("new".into());
    acknowledged.retire_unlisted(after, |_| false);
    assert!(acknowledged.contains("new"), "acknowledged after the mark");
    assert!(!acknowledged.contains("lagging"));
    acknowledged.clear();
    assert!(acknowledged.is_empty());
}

/// Two encrypted whisps from one sender in one conversation, as the viewer
/// opens them: the next is opened ahead while the current is acknowledged.
#[tokio::test]
async fn opening_ahead_while_acknowledging_in_the_same_conversation_keeps_both_keys_straight() {
    const NEXT: &str = "0b7c7e9a-4b1e-4bb4-9d0c-2f8f1c8c6a03";
    let media = Arc::new(Mutex::new(HashMap::<String, Vec<u8>>::new()));
    // Set once the next whisp's ciphertext was fetched; the current whisp's
    // acknowledgment is held until then, so both run at once.
    let fetched_next = Arc::new((Mutex::new(false), std::sync::Condvar::new()));
    let server = {
        let media = Arc::clone(&media);
        let fetched_next = Arc::clone(&fetched_next);
        MockServer::start_concurrent(move |request| match request.path.as_str() {
            "/api/trpc/messages.inbox" => Response::trpc(
                json!([
                    {"deliveryId": "d-1", "messageId": MESSAGE, "senderId": "u2", "groupId": null,
                     "fileUrl": "/media/1", "mimeType": ENCRYPTED_MIME,
                     "createdAt": "2024-01-01T00:00:00.000Z", "conversationId": CONVERSATION},
                    {"deliveryId": "d-2", "messageId": NEXT, "senderId": "u2", "groupId": null,
                     "fileUrl": "/media/2", "mimeType": ENCRYPTED_MIME,
                     "createdAt": "2024-01-01T00:00:01.000Z", "conversationId": CONVERSATION}
                ]),
                Some(json!({"values": {"0.createdAt": ["Date"], "1.createdAt": ["Date"]}})),
            ),
            "/api/trpc/friends.list" => Response::trpc(json!([]), None),
            "/api/trpc/mls.delivery" => {
                let message = if request.input()["deliveryId"] == "d-1" {
                    MESSAGE
                } else {
                    NEXT
                };
                Response::trpc(
                    json!({"kind": "mls", "messageId": message, "conversationId": CONVERSATION, "groupId": null}),
                    None,
                )
            }
            "/api/trpc/messages.markRead" if request.input()["deliveryId"] == "d-1" => {
                let (fetched, changed) = &*fetched_next;
                let (fetched, timeout) = changed
                    .wait_timeout_while(
                        fetched.lock().expect("gate"),
                        std::time::Duration::from_secs(10),
                        |fetched| !*fetched,
                    )
                    .expect("gate");
                if timeout.timed_out() && !*fetched {
                    return Response::trpc_error(
                        500,
                        "the next whisp never opened while this acknowledgment was in flight",
                    );
                }
                Response::trpc(json!({"ok": true}), None)
            }
            "/api/trpc/mls.register"
            | "/api/trpc/messages.markRead"
            | "/api/trpc/messages.cleanupIfAllRead" => Response::trpc(json!({"ok": true}), None),
            path if path.starts_with("/media/") => {
                let body = media
                    .lock()
                    .expect("media")
                    .get(path)
                    .cloned()
                    .unwrap_or_default();
                if path == "/media/2" {
                    let (fetched, changed) = &*fetched_next;
                    *fetched.lock().expect("gate") = true;
                    changed.notify_all();
                }
                Response::bytes(200, &body)
            }
            _ => Response::json(404, &Value::Null),
        })
    };
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    sign_in(&store);
    let core = core_at(&server, root.path(), &store);
    core.refresh_inbox().await.expect("refresh");
    for delivery in core.deliveries.lock().expect("deliveries").values_mut() {
        delivery.file_url = format!("{}{}", server.base_url, delivery.file_url);
    }
    let session = core.active_session().await.expect("session");
    let device = core
        .device(&session, DeviceAccess::CreateIfMissing)
        .await
        .expect("device");
    let mut descriptors = serde_json::Map::new();
    for (message, path, plaintext) in [
        (MESSAGE, "/media/1", b"first"),
        (NEXT, "/media/2", b"later"),
    ] {
        let (ciphertext, key) = ciphertext_for(root.path(), plaintext);
        media.lock().expect("media").insert(path.into(), ciphertext);
        descriptors.insert(
            message.into(),
            json!({"version": 1, "messageId": message, "senderId": "u2", "groupId": null,
                   "key": key, "mimeType": "image/jpeg"}),
        );
    }
    let record = json!({
        "current": {
            "snapshot": "", "cursor": 1,
            "members": [{"deviceId": device.device_id, "userId": "user-1", "signatureKey": "k"}],
            "descriptors": descriptors
        },
        "pending": null
    });
    let sealed =
        whisp_mls::seal_local(record.to_string(), device.storage_key.clone()).expect("seal record");
    fs::write(
        device
            .root
            .join(format!("conversations/{CONVERSATION}.age")),
        whisp_mls::encode_base64(sealed),
    )
    .expect("write record");

    let first = core.open_whisp("d-1".into()).await.expect("open first");
    assert_eq!(
        fs::read(&first.plaintext_path).expect("first plaintext"),
        b"first"
    );
    let (acknowledged, next, refreshed) = tokio::join!(
        core.acknowledge_viewed("d-1".into()),
        core.open_whisp("d-2".into()),
        core.refresh_inbox(),
    );
    acknowledged.expect("acknowledge the current whisp");
    let next = next.expect("open the next whisp while acknowledging");
    refreshed.expect("refresh while opening and acknowledging");
    assert_eq!(
        fs::read(&next.plaintext_path).expect("next plaintext"),
        b"later"
    );

    let config = core.mls_config(&session, &device);
    let descriptor = |message: &'static str| {
        whisp_mls::read_native_descriptor(config.clone(), CONVERSATION.into(), message.into())
    };
    assert!(
        descriptor(MESSAGE).await.expect("lookup").is_none(),
        "the acknowledged whisp's key is retired"
    );
    assert!(
        descriptor(NEXT).await.expect("lookup").is_some(),
        "the whisp opened ahead keeps its key until it is acknowledged"
    );
    assert!(
        core.inbox
            .latest()
            .expect("snapshot")
            .iter()
            .all(|item| item.delivery_id != "d-1"),
        "the refresh never republishes the acknowledged whisp"
    );
    core.release_whisp("d-1".into())
        .await
        .expect("release first");
    core.acknowledge_viewed("d-2".into())
        .await
        .expect("acknowledge next");
    assert!(descriptor(NEXT).await.expect("lookup").is_none());
    core.release_whisp("d-2".into())
        .await
        .expect("release next");
    assert_eq!(plaintext_files(root.path()), 0);
}

/// A server that remembers which deliveries were marked read, like the real
/// one: `messages.inbox` stops listing them and `mls.delivery` refuses them.
/// `messages.markRead` answers with `mark_status` (200 marks the delivery read).
struct ReadServer {
    server: MockServer,
    media: Arc<Mutex<Vec<u8>>>,
    mark_status: Arc<std::sync::atomic::AtomicU16>,
    legacy_gate: Arc<Gate>,
}

/// Holds one download in flight: once `arm`ed, the next request that `pass`es
/// blocks until `open`.
#[derive(Default)]
struct Gate {
    state: Mutex<GateState>,
    changed: std::sync::Condvar,
}

#[derive(Default)]
struct GateState {
    armed: bool,
    held: bool,
    open: bool,
}

impl Gate {
    fn arm(&self) {
        self.state.lock().expect("gate").armed = true;
    }

    fn pass(&self) {
        let mut state = self.state.lock().expect("gate");
        if !std::mem::take(&mut state.armed) {
            return;
        }
        state.held = true;
        while !state.open {
            state = self.changed.wait(state).expect("gate");
        }
    }

    async fn holding(&self) {
        while !self.state.lock().expect("gate").held {
            tokio::time::sleep(std::time::Duration::from_millis(5)).await;
        }
    }

    fn open(&self) {
        self.state.lock().expect("gate").open = true;
        self.changed.notify_all();
    }
}

fn read_server() -> ReadServer {
    let media = Arc::new(Mutex::new(Vec::new()));
    let mark_status = Arc::new(std::sync::atomic::AtomicU16::new(200));
    let legacy_gate = Arc::new(Gate::default());
    let read = Arc::new(Mutex::new(HashSet::<String>::new()));
    let base = Arc::new(Mutex::new(String::new()));
    let server = {
        let (media, mark_status, legacy_gate, read, base) = (
            Arc::clone(&media),
            Arc::clone(&mark_status),
            Arc::clone(&legacy_gate),
            Arc::clone(&read),
            Arc::clone(&base),
        );
        MockServer::start_concurrent(move |request| {
            let read_now = |id: &str| read.lock().expect("read").contains(id);
            let base = base.lock().expect("base").clone();
            match request.path.as_str() {
                "/api/trpc/messages.inbox" => {
                    let rows: Vec<Value> = [
                        json!({"deliveryId": "d-legacy", "messageId": LEGACY_MESSAGE, "senderId": "u3",
                               "groupId": null, "fileUrl": format!("{base}/media/legacy"), "mimeType": "image/jpeg",
                               "createdAt": "2024-01-01T00:00:00.000Z"}),
                        json!({"deliveryId": "d-mls", "messageId": MESSAGE, "senderId": "u2",
                               "groupId": null, "fileUrl": format!("{base}/media/mls"), "mimeType": ENCRYPTED_MIME,
                               "createdAt": "2024-02-29T12:34:56.789Z", "conversationId": CONVERSATION}),
                    ]
                    .into_iter()
                    .filter(|row| !read_now(row["deliveryId"].as_str().unwrap_or_default()))
                    .collect();
                    let meta: serde_json::Map<String, Value> = (0..rows.len())
                        .map(|i| (format!("{i}.createdAt"), json!(["Date"])))
                        .collect();
                    Response::trpc(json!(rows), Some(json!({ "values": meta })))
                }
                "/api/trpc/friends.list" => Response::trpc(json!([]), None),
                "/api/trpc/mls.register" | "/api/trpc/messages.cleanupIfAllRead" => {
                    Response::trpc(json!({"ok": true}), None)
                }
                "/api/trpc/messages.markRead" => {
                    let status = mark_status.load(std::sync::atomic::Ordering::SeqCst);
                    if status != 200 {
                        return Response::trpc_error(status, "the database is unavailable");
                    }
                    let id = request.input()["deliveryId"]
                        .as_str()
                        .unwrap_or_default()
                        .to_owned();
                    read.lock().expect("read").insert(id);
                    Response::trpc(json!({"ok": true}), None)
                }
                "/api/trpc/mls.delivery" => {
                    let id = request.input()["deliveryId"]
                        .as_str()
                        .unwrap_or_default()
                        .to_owned();
                    if read_now(&id) {
                        Response::trpc_error(
                            409,
                            "This whisp has already been viewed on your account.",
                        )
                    } else if id == "d-legacy" {
                        Response::trpc(json!({"kind": "legacy"}), None)
                    } else {
                        Response::trpc(
                            json!({"kind": "mls", "messageId": MESSAGE, "conversationId": CONVERSATION, "groupId": null}),
                            None,
                        )
                    }
                }
                "/media/legacy" => {
                    legacy_gate.pass();
                    Response::bytes(200, b"legacy jpeg")
                }
                "/media/mls" => Response::bytes(200, &media.lock().expect("media")),
                _ => Response::json(404, &Value::Null),
            }
        })
    };
    *base.lock().expect("base") = server.base_url.clone();
    ReadServer {
        server,
        media,
        mark_status,
        legacy_gate,
    }
}

impl ReadServer {
    fn fail_mark_read(&self, status: u16) {
        self.mark_status
            .store(status, std::sync::atomic::Ordering::SeqCst);
    }

    /// A core with a loaded inbox (a fresh process when `store` is reused).
    async fn core(&self, root: &std::path::Path, store: &MemoryStore) -> Arc<WhispCore> {
        let core = core_at(&self.server, root, store);
        core.refresh_inbox().await.expect("refresh");
        core
    }

    /// Seeds d-mls's ciphertext and this device's descriptor for it.
    async fn seed_mls(&self, core: &WhispCore, root: &std::path::Path) -> Device {
        let (ciphertext, key) = ciphertext_for(root, b"secret jpeg");
        *self.media.lock().expect("media") = ciphertext;
        store_descriptor(core, &key, "u2").await
    }
}

fn signed_in_store() -> MemoryStore {
    let store = MemoryStore::default();
    sign_in(&store);
    store
}

fn already_viewed(result: Result<OpenedWhisp, CoreError>) -> bool {
    matches!(
        result,
        Err(CoreError::Server {
            status: 412,
            failure: Some(crate::FailureReason::AlreadyViewed),
            ..
        })
    )
}

async fn descriptor_retired(core: &WhispCore, device: &Device) -> bool {
    let config = core.mls_config(&core.active_session().await.expect("session"), device);
    whisp_mls::read_native_descriptor(config, CONVERSATION.into(), MESSAGE.into())
        .await
        .expect("descriptor lookup")
        .is_none()
}

fn listed(core: &WhispCore, delivery_id: &str) -> bool {
    core.inbox
        .latest()
        .unwrap_or_default()
        .iter()
        .any(|item| item.delivery_id == delivery_id)
}

#[tokio::test]
async fn releasing_before_acknowledging_still_marks_the_whisp_read() {
    let server = read_server();
    let root = tempfile::tempdir().expect("temp dir");
    let core = server.core(root.path(), &signed_in_store()).await;
    let device = server.seed_mls(&core, root.path()).await;
    let opened = core.open_whisp("d-mls".into()).await.expect("open");

    // The viewer moved on: release ran before the acknowledgment.
    core.release_whisp("d-mls".into()).await.expect("release");
    core.acknowledge_viewed("d-mls".into())
        .await
        .expect("acknowledge after release");

    assert!(!std::path::Path::new(&opened.plaintext_path).exists());
    assert_eq!(
        paths(&server.server, "/api/trpc/messages.markRead"),
        [json!({"deliveryId": "d-mls"})]
    );
    assert_eq!(
        paths(&server.server, "/api/trpc/messages.cleanupIfAllRead"),
        [json!({"messageId": MESSAGE})]
    );
    assert!(descriptor_retired(&core, &device).await);
    assert!(!listed(&core, "d-mls"));
    core.refresh_inbox().await.expect("refresh");
    assert!(!listed(&core, "d-mls"));
}

#[tokio::test]
async fn a_failed_acknowledgment_never_reopens_and_is_retried_by_the_next_refresh() {
    let server = read_server();
    let root = tempfile::tempdir().expect("temp dir");
    let core = server.core(root.path(), &signed_in_store()).await;
    let device = server.seed_mls(&core, root.path()).await;
    let opened = core.open_whisp("d-mls".into()).await.expect("open");
    server.fail_mark_read(500);

    assert!(matches!(
        core.acknowledge_viewed("d-mls".into()).await,
        Err(CoreError::Server { status: 500, .. })
    ));
    // The plaintext is gone; only the server's confirmation is still pending.
    assert!(matches!(
        core.release_whisp("d-mls".into()).await,
        Err(CoreError::Server { status: 500, .. })
    ));
    assert!(!std::path::Path::new(&opened.plaintext_path).exists());

    // Shown once: the key is gone and the core refuses it before asking the
    // server, although the server still lists it unread.
    assert!(descriptor_retired(&core, &device).await);
    let authorizations = paths(&server.server, "/api/trpc/mls.delivery").len();
    assert!(already_viewed(core.open_whisp("d-mls".into()).await));
    assert_eq!(
        paths(&server.server, "/api/trpc/mls.delivery").len(),
        authorizations
    );
    core.refresh_inbox()
        .await
        .expect("refresh while marking fails");
    assert!(!listed(&core, "d-mls"));
    assert!(paths(&server.server, "/api/trpc/messages.cleanupIfAllRead").is_empty());

    server.fail_mark_read(200);
    core.refresh_inbox().await.expect("refresh");
    assert_eq!(
        paths(&server.server, "/api/trpc/messages.markRead").last(),
        Some(&json!({"deliveryId": "d-mls"}))
    );
    assert_eq!(
        paths(&server.server, "/api/trpc/messages.cleanupIfAllRead"),
        [json!({"messageId": MESSAGE})]
    );
    assert!(!listed(&core, "d-mls"));
    // Delivered: later refreshes send nothing more.
    let marks = paths(&server.server, "/api/trpc/messages.markRead").len();
    core.refresh_inbox().await.expect("refresh");
    assert_eq!(
        paths(&server.server, "/api/trpc/messages.markRead").len(),
        marks
    );
}

#[tokio::test]
async fn an_acknowledgment_the_app_was_killed_during_is_delivered_after_relaunch() {
    let server = read_server();
    let root = tempfile::tempdir().expect("temp dir");
    let store = signed_in_store();
    let core = server.core(root.path(), &store).await;
    let opened = core.open_whisp("d-legacy".into()).await.expect("open");
    server.fail_mark_read(503);
    assert!(core.acknowledge_viewed("d-legacy".into()).await.is_err());
    // Killed before releasing: nothing in memory survives.
    drop(core);

    let core = server.core(root.path(), &store).await;
    core.purge_plaintext().expect("purge");
    assert!(!std::path::Path::new(&opened.plaintext_path).exists());
    assert!(!listed(&core, "d-legacy"), "still unread on the server");
    assert!(already_viewed(core.open_whisp("d-legacy".into()).await));

    server.fail_mark_read(200);
    core.refresh_inbox().await.expect("refresh");
    assert_eq!(
        paths(&server.server, "/api/trpc/messages.markRead").last(),
        Some(&json!({"deliveryId": "d-legacy"}))
    );
    assert_eq!(
        paths(&server.server, "/api/trpc/messages.cleanupIfAllRead"),
        [json!({"messageId": LEGACY_MESSAGE})]
    );
}

#[tokio::test]
async fn a_whisp_opened_but_never_acknowledged_before_the_app_was_killed_opens_again() {
    let server = read_server();
    let root = tempfile::tempdir().expect("temp dir");
    let store = signed_in_store();
    let core = server.core(root.path(), &store).await;
    let opened = core.open_whisp("d-legacy".into()).await.expect("open");
    drop(core);

    let core = server.core(root.path(), &store).await;
    core.purge_plaintext().expect("purge");
    assert!(!std::path::Path::new(&opened.plaintext_path).exists());
    assert!(listed(&core, "d-legacy"), "never shown, so still unread");
    let reopened = core.open_whisp("d-legacy".into()).await.expect("reopen");
    assert_eq!(
        fs::read(&reopened.plaintext_path).expect("plaintext"),
        b"legacy jpeg"
    );
    assert!(paths(&server.server, "/api/trpc/messages.markRead").is_empty());
}

#[tokio::test]
async fn advancing_and_closing_at_once_mark_only_the_viewed_whisp_read_once() {
    let server = read_server();
    let root = tempfile::tempdir().expect("temp dir");
    let core = server.core(root.path(), &signed_in_store()).await;
    server.seed_mls(&core, root.path()).await;
    core.open_whisp("d-mls".into()).await.expect("open current");
    core.open_whisp("d-legacy".into())
        .await
        .expect("open ahead");

    // Tap then close: the current whisp is acknowledged and released while
    // the one opened ahead is released unseen, all at once.
    let (acknowledged, released, released_ahead, released_again) = tokio::join!(
        core.acknowledge_viewed("d-mls".into()),
        core.release_whisp("d-mls".into()),
        core.release_whisp("d-legacy".into()),
        core.release_whisp("d-mls".into()),
    );
    acknowledged.expect("acknowledge");
    released.expect("release");
    released_ahead.expect("release ahead");
    released_again.expect("release again");

    assert_eq!(
        paths(&server.server, "/api/trpc/messages.markRead"),
        [json!({"deliveryId": "d-mls"})]
    );
    assert_eq!(
        paths(&server.server, "/api/trpc/messages.cleanupIfAllRead"),
        [json!({"messageId": MESSAGE})]
    );
    assert_eq!(plaintext_files(root.path()), 0);
    assert!(core.open_whisp("d-mls".into()).await.is_err());
    // Never shown: it opens again.
    core.open_whisp("d-legacy".into())
        .await
        .expect("reopen the whisp released unseen");
}

#[tokio::test]
async fn a_media_key_that_cannot_be_retired_never_holds_back_marking_whisps_read() {
    let server = read_server();
    let root = tempfile::tempdir().expect("temp dir");
    let core = server.core(root.path(), &signed_in_store()).await;
    let device = server.seed_mls(&core, root.path()).await;
    core.open_whisp("d-mls".into()).await.expect("open mls");
    core.open_whisp("d-legacy".into())
        .await
        .expect("open legacy");
    // The conversation's encryption state became unreadable: retiring d-mls's
    // key fails on every attempt.
    fs::write(
        device
            .root
            .join(format!("conversations/{CONVERSATION}.age")),
        "unreadable",
    )
    .expect("corrupt record");
    server.fail_mark_read(503);
    for delivery in ["d-mls", "d-legacy"] {
        assert!(core.acknowledge_viewed(delivery.into()).await.is_err());
        assert!(core.release_whisp(delivery.into()).await.is_err());
    }

    server.fail_mark_read(200);
    core.refresh_inbox().await.expect("refresh");

    let marked = paths(&server.server, "/api/trpc/messages.markRead");
    assert!(marked.contains(&json!({"deliveryId": "d-mls"})));
    assert!(marked.contains(&json!({"deliveryId": "d-legacy"})));
    let cleaned = paths(&server.server, "/api/trpc/messages.cleanupIfAllRead");
    assert!(cleaned.contains(&json!({"messageId": MESSAGE})));
    assert!(cleaned.contains(&json!({"messageId": LEGACY_MESSAGE})));
    // Still consumed here while its key waits to be retired.
    assert!(already_viewed(core.open_whisp("d-mls".into()).await));
    assert!(!listed(&core, "d-mls"));
}

#[tokio::test]
async fn a_receipt_that_keeps_failing_never_holds_back_the_others() {
    let server = read_server();
    let root = tempfile::tempdir().expect("temp dir");
    let core = server.core(root.path(), &signed_in_store()).await;
    let device = server.seed_mls(&core, root.path()).await;
    // Delivered first, and fails on every attempt: its conversation's
    // encryption state is unreadable.
    let stuck = "7c2f3a1e-0000-4bb4-9d0c-2f8f1c8c6a03";
    fs::write(
        device.root.join(format!("conversations/{stuck}.age")),
        "unreadable",
    )
    .expect("corrupt record");
    core.record_receipt(
        &device.user_id,
        crate::receipts::Receipt::new("d-0-stuck", MESSAGE, &device.device_id, Some(stuck)),
    )
    .await
    .expect("record");
    core.open_whisp("d-legacy".into()).await.expect("open");
    server.fail_mark_read(503);
    assert!(core.acknowledge_viewed("d-legacy".into()).await.is_err());
    assert!(core.release_whisp("d-legacy".into()).await.is_err());

    server.fail_mark_read(200);
    core.refresh_inbox().await.expect("refresh");

    assert_eq!(
        paths(&server.server, "/api/trpc/messages.markRead").last(),
        Some(&json!({"deliveryId": "d-legacy"}))
    );
    assert_eq!(
        core.pending_receipts(&core.active_session().await.expect("session"))
            .await
            .expect("pending"),
        ["d-0-stuck"]
    );
}

#[tokio::test]
async fn an_open_still_downloading_when_its_whisp_is_viewed_elsewhere_never_shows_it_again() {
    let server = read_server();
    let root = tempfile::tempdir().expect("temp dir");
    let core = server.core(root.path(), &signed_in_store()).await;
    server.legacy_gate.arm();
    let slow = tokio::spawn({
        let core = Arc::clone(&core);
        async move { core.open_whisp("d-legacy".into()).await }
    });
    server.legacy_gate.holding().await;

    // A second open of the same whisp finishes first and is viewed, fully
    // delivered, and dropped from the next listing.
    core.open_whisp("d-legacy".into()).await.expect("open");
    core.acknowledge_viewed("d-legacy".into())
        .await
        .expect("acknowledge");
    core.release_whisp("d-legacy".into())
        .await
        .expect("release");
    core.refresh_inbox().await.expect("refresh");
    assert!(!listed(&core, "d-legacy"));

    server.legacy_gate.open();
    assert!(already_viewed(slow.await.expect("slow open")));
    assert_eq!(plaintext_files(root.path()), 0);
}
