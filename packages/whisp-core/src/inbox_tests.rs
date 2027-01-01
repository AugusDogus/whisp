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
    /// Holds the next claim (already committed on the server) until released.
    held: Arc<Mutex<Option<HeldClaim>>>,
}

struct HeldClaim {
    reached: tokio::sync::mpsc::UnboundedSender<()>,
    release: std::sync::mpsc::Receiver<()>,
}

impl Server {
    /// The next claim commits, then waits: `reached` fires, and the response
    /// leaves once the returned sender sends or drops.
    fn hold_claim(
        &self,
    ) -> (
        tokio::sync::mpsc::UnboundedReceiver<()>,
        std::sync::mpsc::Sender<()>,
    ) {
        let (reached, reached_rx) = tokio::sync::mpsc::unbounded_channel();
        let (release, release_rx) = std::sync::mpsc::channel();
        *self.held.lock().expect("held") = Some(HeldClaim {
            reached,
            release: release_rx,
        });
        (reached_rx, release)
    }
}

fn server() -> Server {
    let held: Arc<Mutex<Option<HeldClaim>>> = Arc::new(Mutex::new(None));
    let media = Arc::new(Mutex::new(Vec::new()));
    let authorization = Arc::new(Mutex::new(json!({
        "kind": "mls", "messageId": MESSAGE, "conversationId": CONVERSATION, "groupId": null
    })));
    let server = {
        let media = Arc::clone(&media);
        let authorization = Arc::clone(&authorization);
        let held = Arc::clone(&held);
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
            "/api/trpc/mls.claimView" => {
                let hold = held.lock().expect("held").take();
                if let Some(hold) = hold {
                    let _ = hold.reached.send(());
                    let _ = hold
                        .release
                        .recv_timeout(std::time::Duration::from_secs(10));
                }
                let mut mode = authorization.lock().expect("authorization");
                match mode.as_str() {
                    Some("viewed") => Response::json(
                        412,
                        &json!({"error": {"json": {"message": "Viewed elsewhere",
                            "data": {"httpStatus": 412, "reason": "already_viewed"}}}}),
                    ),
                    Some("lost") => {
                        *mode = json!("retry");
                        Response::trpc_error(503, "upstream failed after commit")
                    }
                    Some("down") => Response::trpc_error(503, "upstream unavailable"),
                    Some("invalid") => Response::trpc(json!({"claimed": false}), None),
                    _ => Response::trpc(json!({"claimed": true}), None),
                }
            }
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
        held,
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

    assert!(paths(&server.server, "/api/trpc/mls.claimView").is_empty());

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
    assert!(!listed(&core, "d-mls"));
}

#[tokio::test]
async fn only_the_same_claim_can_retry_a_lost_response() {
    let server = server();
    let root = tempfile::tempdir().expect("temp dir");
    let (core, _store) = signed_in_core(&server, root.path()).await;
    let opened = core.open_whisp("d-legacy".into()).await.expect("prepare");
    *server.authorization.lock().expect("authorization") = json!("lost");
    core.confirm_unviewed("d-legacy".into())
        .await
        .expect("retry");
    assert!(
        !listed(&core, "d-legacy"),
        "a missing display callback cannot restore the inbox row"
    );
    let claims = paths(&server.server, "/api/trpc/mls.claimView");
    assert_eq!(claims.len(), 2);
    assert_eq!(claims[0], claims[1]);
    assert!(claims[0]["attemptId"].is_string());
    assert!(core.confirm_unviewed("d-legacy".into()).await.is_err());
    assert!(
        std::path::Path::new(&opened.plaintext_path).exists(),
        "winner still owns the file"
    );
    core.release_whisp("d-legacy".into())
        .await
        .expect("close during claim");
    assert!(!std::path::Path::new(&opened.plaintext_path).exists());
    assert_eq!(
        paths(&server.server, "/api/trpc/messages.cleanupIfAllRead").len(),
        1
    );
}

/// Poll through the view lock, but keep the session worker from completing
/// until the poll returns. A fast worker could otherwise reach the server.
fn claim_in_preflight(
    core: &WhispCore,
    store: &MemoryStore,
) -> impl Future<Output = Result<(), CoreError>> + Unpin {
    let mut claim = Box::pin(core.confirm_unviewed("d-legacy".into()));
    let _held = store.values.lock().expect("store");
    let mut cx = std::task::Context::from_waker(std::task::Waker::noop());
    assert!(claim.as_mut().poll(&mut cx).is_pending());
    assert!(core.session_reads.has_inflight(), "session check started");
    claim
}

#[tokio::test]
async fn closing_during_preflight_does_not_claim_or_release_a_reopened_file() {
    let server = server();
    let root = tempfile::tempdir().expect("temp dir");
    let (core, store) = signed_in_core(&server, root.path()).await;
    core.open_whisp("d-legacy".into()).await.expect("prepare");
    let confirm = claim_in_preflight(&core, &store);
    let close = core.release_whisp("d-legacy".into());
    tokio::pin!(close);
    tokio::select! {
        biased;
        result = &mut close => panic!("close finished while claiming: {result:?}"),
        () = std::future::ready(()) => {}
    }
    let next = core.open_whisp("d-legacy".into()).await.expect("reopen");
    assert!(confirm.await.is_err());
    close.await.expect("close");
    assert!(paths(&server.server, "/api/trpc/mls.claimView").is_empty());
    assert!(std::path::Path::new(&next.plaintext_path).exists());
    assert!(listed(&core, "d-legacy"));
}

/// A close of an abandoned claim finishes after the whisp was reopened, shown
/// and closed before its acknowledgment: the late acknowledgment still marks
/// the reopened whisp read.
#[tokio::test]
async fn a_stale_close_never_forgets_a_later_release_awaiting_acknowledgment() {
    let server = server();
    let root = tempfile::tempdir().expect("temp dir");
    let (core, store) = signed_in_core(&server, root.path()).await;
    core.open_whisp("d-legacy".into()).await.expect("prepare");
    let confirm = claim_in_preflight(&core, &store);
    let mut close = Box::pin(core.release_whisp("d-legacy".into()));
    tokio::select! {
        biased;
        result = &mut close => panic!("close finished while claiming: {result:?}"),
        () = std::future::ready(()) => {}
    }
    assert!(confirm.await.is_err(), "the closed preparation never shows");
    // Reopened and shown without a claim, then closed before acknowledging.
    core.open_whisp("d-legacy".into()).await.expect("reopen");
    core.release_whisp("d-legacy".into())
        .await
        .expect("close the reopened whisp");
    close.await.expect("stale close");
    core.acknowledge_viewed("d-legacy".into())
        .await
        .expect("acknowledge after close");
    assert_eq!(
        paths(&server.server, "/api/trpc/messages.markRead"),
        [json!({"deliveryId": "d-legacy"})]
    );
    assert!(paths(&server.server, "/api/trpc/mls.claimView").is_empty());
}

/// Two viewers claim one prepared whisp. The first claim fails, and its
/// release runs only after the second viewer could take the view lock: the
/// second must never claim the view whose plaintext that release deletes.
#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn a_viewer_waiting_on_a_failed_claim_never_claims_its_released_file() {
    let server = server();
    let root = tempfile::tempdir().expect("temp dir");
    let (core, _store) = signed_in_core(&server, root.path()).await;
    let opened = core.open_whisp("d-legacy".into()).await.expect("prepare");
    let (mut reached, release) = server.hold_claim();
    let first = core.confirm_unviewed("d-legacy".into());
    tokio::pin!(first);
    tokio::select! {
        result = &mut first => panic!("the claim finished while held: {result:?}"),
        _ = reached.recv() => {}
    }
    let second = core.confirm_unviewed("d-legacy".into());
    tokio::pin!(second);
    tokio::select! {
        biased;
        result = &mut second => panic!("a second claim passed the first: {result:?}"),
        () = std::future::ready(()) => {}
    }
    // The first claim fails after its request (and retry) went out.
    *server.authorization.lock().expect("authorization") = json!("down");
    release.send(()).expect("release");
    eventually("the first claim failing", || {
        paths(&server.server, "/api/trpc/mls.claimView").len() == 2
    })
    .await;
    // Any later claim would succeed. `first` is not polled: its release waits.
    *server.authorization.lock().expect("authorization") = Value::Null;
    let (mut reached, release) = server.hold_claim();
    let second = tokio::select! {
        result = &mut second => result,
        _ = reached.recv() => {
            panic!("a second claim started on a view the first viewer is releasing")
        }
    };
    assert!(
        matches!(second, Err(CoreError::InvalidInput { .. })),
        "{second:?}"
    );
    drop(release);
    assert!(matches!(
        first.await,
        Err(CoreError::Server { status: 503, .. })
    ));
    assert!(!std::path::Path::new(&opened.plaintext_path).exists());
    assert!(paths(&server.server, "/api/trpc/messages.markRead").is_empty());
    assert!(listed(&core, "d-legacy"), "never shown, so still unread");
    // Retrying the released view claims nothing; a fresh preparation can.
    assert!(core.confirm_unviewed("d-legacy".into()).await.is_err());
    assert_eq!(paths(&server.server, "/api/trpc/mls.claimView").len(), 2);
    let next = core.open_whisp("d-legacy".into()).await.expect("reopen");
    core.confirm_unviewed("d-legacy".into())
        .await
        .expect("claim the fresh preparation");
    assert!(std::path::Path::new(&next.plaintext_path).exists());
    assert_eq!(paths(&server.server, "/api/trpc/mls.claimView").len(), 3);
}

/// A claim failed, and its viewer has not resumed to release the file yet. A
/// fresh open prepares the whisp again instead of handing out the abandoned
/// preparation (or discarding the fresh file for it), and the late release
/// never deletes the fresh file.
#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn an_open_after_a_failed_claim_never_returns_the_abandoned_preparation() {
    let server = server();
    let root = tempfile::tempdir().expect("temp dir");
    let (core, _store) = signed_in_core(&server, root.path()).await;
    let opened = core.open_whisp("d-legacy".into()).await.expect("prepare");
    let (mut reached, release) = server.hold_claim();
    let first = core.confirm_unviewed("d-legacy".into());
    tokio::pin!(first);
    tokio::select! {
        result = &mut first => panic!("the claim finished while held: {result:?}"),
        _ = reached.recv() => {}
    }
    *server.authorization.lock().expect("authorization") = json!("down");
    release.send(()).expect("release");
    // The claim fails in its own task; `first` is not polled, so its release waits.
    eventually("the failed claim abandoning its view", || {
        core.opened
            .lock()
            .expect("opened")
            .get("d-legacy")
            .is_some_and(OpenedRecord::abandoned)
    })
    .await;
    *server.authorization.lock().expect("authorization") = Value::Null;
    let next = core.open_whisp("d-legacy".into()).await.expect("reopen");
    assert_ne!(next.plaintext_path, opened.plaintext_path);
    assert!(!std::path::Path::new(&opened.plaintext_path).exists());
    assert!(matches!(
        first.await,
        Err(CoreError::Server { status: 503, .. })
    ));
    assert!(std::path::Path::new(&next.plaintext_path).exists());
    core.confirm_unviewed("d-legacy".into())
        .await
        .expect("claim the fresh preparation");
    assert!(std::path::Path::new(&next.plaintext_path).exists());
    assert_eq!(paths(&server.server, "/api/trpc/mls.claimView").len(), 3);
}

/// The preparation `delivery_id` registered right now, if any.
fn registered(core: &WhispCore, delivery_id: &str) -> Option<(Arc<View>, PathBuf)> {
    core.opened
        .lock()
        .expect("opened")
        .get(delivery_id)
        .and_then(|record| {
            Some((
                Arc::clone(&record.first_view()?.view),
                record.plaintext.clone(),
            ))
        })
}

/// Marks the registered preparation abandoned, as a failed claim leaves it
/// until its viewer resumes to release it.
fn abandon(core: &WhispCore, delivery_id: &str) -> (Arc<View>, PathBuf) {
    let (view, plaintext) = registered(core, delivery_id).expect("prepared");
    view.set(ViewState::Abandoned);
    (view, plaintext)
}

/// Cancel after unregistering the abandoned preparation, before its file
/// is removed. Neither preparation should survive the cancelled reopen.
#[tokio::test]
async fn a_reopen_cancelled_after_a_failed_claim_leaves_no_unseen_plaintext() {
    let server = server();
    let root = tempfile::tempdir().expect("temp dir");
    let (core, _store) = signed_in_core(&server, root.path()).await;
    core.open_whisp("d-legacy".into()).await.expect("prepare");
    let (old, old_plaintext) = abandon(&core, "d-legacy");
    let mut retry = Box::pin(core.open_whisp_impl("d-legacy".into()));
    loop {
        let polled =
            std::future::poll_fn(|cx| std::task::Poll::Ready(retry.as_mut().poll(cx))).await;
        if let std::task::Poll::Ready(result) = polled {
            panic!("the reopen finished without a cancellation point: {result:?}");
        }
        if registered(&core, "d-legacy").is_none_or(|(view, _)| !Arc::ptr_eq(&view, &old)) {
            assert!(
                registered(&core, "d-legacy").is_none(),
                "a fresh preparation was registered before the reopen returned"
            );
            break;
        }
        tokio::task::yield_now().await;
    }
    drop(retry);
    // The abandoned claim's late release finds nothing of its own.
    core.release_view("d-legacy".into(), Some(&old))
        .await
        .expect("late release");
    eventually("unseen plaintext being removed", || {
        plaintext_files(root.path()) == 0
    })
    .await;
    assert!(!old_plaintext.exists());
    assert!(registered(&core, "d-legacy").is_none());
    let next = core.open_whisp("d-legacy".into()).await.expect("reopen");
    assert!(std::path::Path::new(&next.plaintext_path).exists());
}

/// A reopen after a failed claim returns as soon as its preparation is
/// registered, and the failed claim's late release never deletes it.
#[tokio::test]
async fn a_reopen_after_a_failed_claim_keeps_its_file_through_the_late_release() {
    let server = server();
    let root = tempfile::tempdir().expect("temp dir");
    let (core, _store) = signed_in_core(&server, root.path()).await;
    core.open_whisp("d-legacy".into()).await.expect("prepare");
    let (old, old_plaintext) = abandon(&core, "d-legacy");
    let mut retry = Box::pin(core.open_whisp_impl("d-legacy".into()));
    let next = loop {
        let polled =
            std::future::poll_fn(|cx| std::task::Poll::Ready(retry.as_mut().poll(cx))).await;
        match polled {
            std::task::Poll::Ready(result) => break result.expect("reopen"),
            std::task::Poll::Pending => assert!(
                registered(&core, "d-legacy").is_none_or(|(view, _)| Arc::ptr_eq(&view, &old)),
                "a fresh preparation was registered while the reopen could still be cancelled"
            ),
        }
        tokio::task::yield_now().await;
    };
    let (view, plaintext) = registered(&core, "d-legacy").expect("registered");
    assert!(!Arc::ptr_eq(&view, &old));
    assert_eq!(plaintext.to_string_lossy(), next.plaintext_path);
    core.release_view("d-legacy".into(), Some(&old))
        .await
        .expect("late release");
    assert!(!old_plaintext.exists());
    assert!(plaintext.exists(), "the late release kept the fresh file");
    assert_eq!(plaintext_files(root.path()), 1);
    core.confirm_unviewed("d-legacy".into())
        .await
        .expect("claim the fresh preparation");
}

/// The abandoned plaintext cannot be removed: the reopen fails without
/// registering (or keeping) its fresh plaintext, and the next reopen works.
#[tokio::test]
async fn a_reopen_that_cannot_remove_the_abandoned_file_keeps_no_fresh_file() {
    let server = server();
    let root = tempfile::tempdir().expect("temp dir");
    let (core, _store) = signed_in_core(&server, root.path()).await;
    core.open_whisp("d-legacy".into()).await.expect("prepare");
    let (old, old_plaintext) = abandon(&core, "d-legacy");
    fs::remove_file(&old_plaintext).expect("remove abandoned file");
    fs::create_dir_all(old_plaintext.join("busy")).expect("undeletable stand-in");
    assert!(matches!(
        core.open_whisp("d-legacy".into()).await,
        Err(CoreError::Storage { .. })
    ));
    assert!(registered(&core, "d-legacy").is_none());
    eventually("the fresh plaintext being removed", || {
        plaintext_files(root.path()) == 1
    })
    .await;
    core.release_view("d-legacy".into(), Some(&old))
        .await
        .expect("late release");
    let next = core.open_whisp("d-legacy".into()).await.expect("reopen");
    assert!(std::path::Path::new(&next.plaintext_path).exists());
    assert!(registered(&core, "d-legacy").is_some());
}

/// The first claim fails while a second viewer is queued on its view and not
/// polled yet, so the view passes straight to that waiter. A reopen still
/// sees the abandoned preparation and prepares the whisp again.
#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn a_reopen_sees_a_failed_claim_even_while_another_viewer_is_queued_on_it() {
    let server = server();
    let root = tempfile::tempdir().expect("temp dir");
    let (core, _store) = signed_in_core(&server, root.path()).await;
    let opened = core.open_whisp("d-legacy".into()).await.expect("prepare");
    let (mut reached, release) = server.hold_claim();
    let mut first = Box::pin(core.confirm_unviewed("d-legacy".into()));
    tokio::select! {
        result = &mut first => panic!("the claim finished while held: {result:?}"),
        _ = reached.recv() => {}
    }
    let mut second = Box::pin(core.confirm_unviewed("d-legacy".into()));
    tokio::select! {
        biased;
        result = &mut second => panic!("a second claim passed the first: {result:?}"),
        () = std::future::ready(()) => {}
    }
    *server.authorization.lock().expect("authorization") = json!("down");
    release.send(()).expect("release");
    // Neither viewer is polled: the first's release waits, and the second
    // holds the view without having looked at it.
    eventually("the failed claim abandoning its view", || {
        registered(&core, "d-legacy").is_some_and(|(view, _)| view.state() == ViewState::Abandoned)
    })
    .await;
    *server.authorization.lock().expect("authorization") = Value::Null;
    let next = core.open_whisp("d-legacy".into()).await.expect("reopen");
    assert_ne!(next.plaintext_path, opened.plaintext_path);
    assert!(!std::path::Path::new(&opened.plaintext_path).exists());
    assert!(matches!(second.await, Err(CoreError::InvalidInput { .. })));
    assert!(matches!(
        first.await,
        Err(CoreError::Server { status: 503, .. })
    ));
    assert!(std::path::Path::new(&next.plaintext_path).exists());
    core.confirm_unviewed("d-legacy".into())
        .await
        .expect("claim the fresh preparation");
    assert_eq!(paths(&server.server, "/api/trpc/mls.claimView").len(), 3);
}

/// The first viewer leaves during its preflight while a second waits on the
/// view: the second never claims the plaintext the first viewer's release
/// deletes, and the whisp stays unread for a fresh preparation.
#[tokio::test]
async fn a_viewer_waiting_on_a_cancelled_claim_never_claims_its_released_file() {
    let server = server();
    let root = tempfile::tempdir().expect("temp dir");
    let (core, store) = signed_in_core(&server, root.path()).await;
    let opened = core.open_whisp("d-legacy".into()).await.expect("prepare");
    let first = claim_in_preflight(&core, &store);
    let mut second = Box::pin(core.confirm_unviewed("d-legacy".into()));
    tokio::select! {
        biased;
        result = &mut second => panic!("a second claim passed the first: {result:?}"),
        () = std::future::ready(()) => {}
    }
    // The first viewer leaves while the second waits on the view. Its release
    // has not run yet: the second gives up before any preflight of its own.
    drop(first);
    let second = tokio::select! {
        biased;
        result = &mut second => result,
        () = std::future::ready(()) => panic!("the second viewer started its own preflight"),
    };
    assert!(
        matches!(second, Err(CoreError::InvalidInput { .. })),
        "{second:?}"
    );
    let plaintext = std::path::PathBuf::from(&opened.plaintext_path);
    eventually("releasing the abandoned preparation", || {
        !plaintext.exists()
    })
    .await;
    assert!(paths(&server.server, "/api/trpc/mls.claimView").is_empty());
    assert!(listed(&core, "d-legacy"));
    let next = core.open_whisp("d-legacy".into()).await.expect("reopen");
    core.confirm_unviewed("d-legacy".into())
        .await
        .expect("claim the fresh preparation");
    assert!(std::path::Path::new(&next.plaintext_path).exists());
    assert_eq!(paths(&server.server, "/api/trpc/mls.claimView").len(), 1);
}

#[tokio::test]
async fn a_failed_session_check_releases_the_prepared_file_without_claiming() {
    let server = server();
    let root = tempfile::tempdir().expect("temp dir");
    let (core, store) = signed_in_core(&server, root.path()).await;
    let opened = core.open_whisp("d-legacy".into()).await.expect("prepare");
    *store.locked.lock().expect("lock flag") = true;
    assert!(matches!(
        core.confirm_unviewed("d-legacy".into()).await,
        Err(CoreError::ProtectedDataUnavailable)
    ));
    assert!(paths(&server.server, "/api/trpc/mls.claimView").is_empty());
    assert!(!std::path::Path::new(&opened.plaintext_path).exists());
    assert!(listed(&core, "d-legacy"));
}

#[tokio::test]
async fn no_positive_claim_means_no_display() {
    let server = server();
    let root = tempfile::tempdir().expect("temp dir");
    let (core, _store) = signed_in_core(&server, root.path()).await;
    let opened = core.open_whisp("d-legacy".into()).await.expect("prepare");
    *server.authorization.lock().expect("authorization") = json!("invalid");
    assert!(core.confirm_unviewed("d-legacy".into()).await.is_err());
    assert!(!std::path::Path::new(&opened.plaintext_path).exists());
    assert!(paths(&server.server, "/api/trpc/messages.markRead").is_empty());
}

/// Polls `done` for up to five seconds.
async fn eventually(what: &str, done: impl Fn() -> bool) {
    let deadline = std::time::Instant::now() + std::time::Duration::from_secs(5);
    while !done() {
        assert!(
            std::time::Instant::now() < deadline,
            "{what} never happened"
        );
        tokio::time::sleep(std::time::Duration::from_millis(5)).await;
    }
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn a_claim_whose_viewer_left_is_still_recorded_and_its_plaintext_deleted() {
    let server = server();
    let root = tempfile::tempdir().expect("temp dir");
    let (core, _store) = signed_in_core(&server, root.path()).await;
    let opened = core.open_whisp("d-legacy".into()).await.expect("prepare");
    let (mut reached, release) = server.hold_claim();
    {
        let confirm = core.confirm_unviewed("d-legacy".into());
        tokio::pin!(confirm);
        tokio::select! {
            result = &mut confirm => panic!("the claim finished while held: {result:?}"),
            _ = reached.recv() => {}
        }
        // The viewer closes while the server holds the committed claim.
    }
    // Hold delivery so the first reopen sees the pending receipt even when
    // the server responds faster than the test can observe the cleanup.
    let pending = core.receipt_delivery.lock().await;
    release.send(()).expect("release");
    let plaintext = std::path::PathBuf::from(&opened.plaintext_path);
    eventually("cleanup", || {
        !plaintext.exists() && !listed(&core, "d-legacy")
    })
    .await;
    assert!(already_viewed(core.open_whisp("d-legacy".into()).await));
    drop(pending);
    eventually("marking it read", || {
        paths(&server.server, "/api/trpc/messages.markRead") == [json!({"deliveryId": "d-legacy"})]
    })
    .await;
    // The server logs the request before the client removes its receipt.
    // Wait for delivery to finish and verify the whisp is still unavailable.
    drop(core.receipt_delivery.lock().await);
    assert_eq!(paths(&server.server, "/api/trpc/mls.claimView").len(), 1);
    assert!(matches!(
        core.open_whisp("d-legacy".into()).await,
        Err(CoreError::NotFound { .. })
    ));
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn a_claim_interrupted_by_sign_out_never_shows_or_marks_for_another_session() {
    let server = server();
    let root = tempfile::tempdir().expect("temp dir");
    let (core, _store) = signed_in_core(&server, root.path()).await;
    let opened = core.open_whisp("d-legacy".into()).await.expect("prepare");
    let (mut reached, release) = server.hold_claim();
    let confirm = {
        let core = Arc::clone(&core);
        tokio::spawn(async move { core.confirm_unviewed("d-legacy".into()).await })
    };
    reached.recv().await.expect("claim sent");
    let sign_out = {
        let core = Arc::clone(&core);
        tokio::spawn(async move { core.sign_out().await })
    };
    eventually("signing out", || {
        core.session_state() == crate::SessionState::SignedOut
    })
    .await;
    release.send(()).expect("release");
    assert!(
        confirm.await.expect("joined").is_err(),
        "nothing shows after sign-out"
    );
    sign_out.await.expect("joined").expect("sign out");
    assert!(!std::path::Path::new(&opened.plaintext_path).exists());
    assert!(paths(&server.server, "/api/trpc/messages.markRead").is_empty());
}

#[tokio::test]
async fn a_claimed_whisp_whose_receipt_cannot_be_saved_shows_once() {
    use std::os::unix::fs::PermissionsExt;
    let server = server();
    let root = tempfile::tempdir().expect("temp dir");
    let (core, _store) = signed_in_core(&server, root.path()).await;
    let opened = core.open_whisp("d-legacy".into()).await.expect("prepare");

    let receipts = crate::device::AccountPaths::new(&core.config.app_data_dir, "user-1").receipts;
    let parent = receipts.parent().expect("account dir").to_path_buf();
    fs::create_dir_all(&parent).expect("account dir");
    let _ = fs::remove_dir_all(&receipts);
    fs::set_permissions(&parent, fs::Permissions::from_mode(0o555)).expect("read-only");
    let confirmed = core.confirm_unviewed("d-legacy".into()).await;
    fs::set_permissions(&parent, fs::Permissions::from_mode(0o755)).expect("writable");
    // The server consumed its only view: show it rather than lose it.
    confirmed.expect("the claimed whisp shows");
    assert!(std::path::Path::new(&opened.plaintext_path).exists());
    assert!(!listed(&core, "d-legacy"));
    assert_eq!(
        paths(&server.server, "/api/trpc/messages.markRead"),
        [json!({"deliveryId": "d-legacy"})],
        "the server learns it was viewed without waiting for a receipt"
    );
    core.acknowledge_viewed("d-legacy".into())
        .await
        .expect("acknowledge");
    core.release_whisp("d-legacy".into())
        .await
        .expect("release");
    assert!(!std::path::Path::new(&opened.plaintext_path).exists());
    assert!(already_viewed(core.open_whisp("d-legacy".into()).await));
    assert_eq!(paths(&server.server, "/api/trpc/mls.claimView").len(), 1);
}

#[tokio::test]
async fn inbox_prefetch_reuses_ciphertext_only_after_fresh_authorization() {
    let server = read_server();
    let root = tempfile::tempdir().expect("temp dir");
    let store = signed_in_store();
    let core = core_at(&server.server, root.path(), &store);
    server.seed_mls(&core, root.path()).await;
    core.refresh_inbox().await.expect("load");
    core.refresh_inbox().await.expect("poll again");
    tokio::time::timeout(std::time::Duration::from_secs(5), async {
        while paths(&server.server, "/media/mls").is_empty() {
            tokio::time::sleep(std::time::Duration::from_millis(10)).await;
        }
    })
    .await
    .expect("encrypted prefetch");
    assert!(paths(&server.server, "/media/legacy").is_empty());
    assert!(paths(&server.server, "/api/trpc/mls.delivery").is_empty());
    assert!(paths(&server.server, "/api/trpc/mls.claimView").is_empty());
    assert_eq!(plaintext_files(root.path()), 0);
    let opened = core.open_whisp("d-mls".into()).await.expect("prepare");
    assert_eq!(paths(&server.server, "/api/trpc/mls.delivery").len(), 1);
    assert_eq!(paths(&server.server, "/media/mls").len(), 1);
    assert_eq!(
        fs::read(&opened.plaintext_path).expect("photo"),
        b"secret jpeg"
    );
    core.release_whisp("d-mls".into()).await.expect("close");
    assert!(paths(&server.server, "/api/trpc/messages.markRead").is_empty());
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
    assert!(
        !root.path().join("cache/whisp-ciphertext").exists(),
        "ciphertext streams through decryption, never to disk"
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

#[tokio::test]
async fn cancelling_mls_sync_keeps_device_lease_until_blocking_worker_finishes() {
    let (entered_tx, mut entered_rx) = tokio::sync::mpsc::unbounded_channel();
    let (release_tx, release_rx) = std::sync::mpsc::channel();
    let entered = Arc::new(Mutex::new(Some(entered_tx)));
    let release = Arc::new(Mutex::new(Some(release_rx)));
    let server = MockServer::start(move |request| match request.path.as_str() {
        "/api/trpc/messages.inbox" => Response::trpc(
            json!([
                {"deliveryId": "d-mls", "messageId": MESSAGE, "senderId": "u2",
                 "groupId": null, "fileUrl": "/media/mls", "mimeType": ENCRYPTED_MIME,
                 "thumbhash": null, "createdAt": "2024-02-29T12:34:56.789Z",
                 "conversationId": CONVERSATION}
            ]),
            Some(json!({"values": {
                "0.createdAt": ["Date"], "0.groupId": ["undefined"], "0.thumbhash": ["undefined"]
            }})),
        ),
        "/api/trpc/friends.list" => Response::trpc(json!([]), None),
        "/api/trpc/mls.register" => Response::trpc(json!({"ok": true}), None),
        "/api/trpc/mls.delivery" => Response::trpc(
            json!({
                "kind": "mls",
                "messageId": MESSAGE,
                "conversationId": CONVERSATION,
                "groupId": null
            }),
            None,
        ),
        "/api/trpc/mls.sync" => {
            if let Some(tx) = entered.lock().expect("entered").take() {
                let _ = tx.send(());
            }
            if let Some(rx) = release.lock().expect("release").take() {
                let _ = rx.recv();
            }
            Response::trpc(
                json!({"conversation": {"revision": 0}, "welcome": null, "events": []}),
                None,
            )
        }
        other => panic!("unexpected path: {other}"),
    });
    let root = tempfile::tempdir().expect("temp dir");
    let store = signed_in_store();
    let core = Arc::new(core_at(&server, root.path(), &store));
    let session = core.active_session().await.expect("session");
    let device = core
        .device(&session, crate::device::DeviceAccess::CreateIfMissing)
        .await
        .expect("device");
    core.refresh_inbox().await.expect("refresh");

    // Start opening an uncached MLS whisp so `sync_native_conversation_locked`
    // enters the blocking worker and pauses on `/api/trpc/mls.sync`.
    let handle = tokio::spawn({
        let core = Arc::clone(&core);
        async move { core.open_whisp("d-mls".into()).await }
    });
    entered_rx.recv().await.expect("worker entered mls.sync");

    // Cancel the async caller while the blocking MLS worker is still running.
    handle.abort();
    assert!(handle.await.expect_err("cancelled").is_cancelled());

    // The device lease MUST remain held until the blocking worker finishes.
    let contender = tokio::time::timeout(
        std::time::Duration::from_millis(120),
        crate::device::lease(&device.root),
    )
    .await;
    assert!(
        contender.is_err(),
        "device lease must not be released while a cancelled blocking worker is still running"
    );

    // Let the blocking worker finish; the lease must then be immediately acquirable.
    let _ = release_tx.send(());
    tokio::time::timeout(
        std::time::Duration::from_secs(3),
        crate::device::lease(&device.root),
    )
    .await
    .expect("lease released after worker finished")
    .expect("acquire lease");
}

#[tokio::test]
async fn recover_conversation_replaces_only_target_conversation_and_preserves_other_state() {
    let replaced = Arc::new(Mutex::new(Vec::<Value>::new()));
    let replaced_log = Arc::clone(&replaced);
    let server = MockServer::start(move |request| match request.path.as_str() {
        "/api/trpc/mls.replaceConversation" => {
            replaced_log.lock().expect("log").push(request.input());
            Response::trpc(
                json!({"replaced": true, "conversationId": whisp_mls::new_id()}),
                None,
            )
        }
        other => panic!("unexpected path: {other}"),
    });
    let root = tempfile::tempdir().expect("temp dir");
    let store = signed_in_store();
    let core = core_at(&server, root.path(), &store);
    let session = core.active_session().await.expect("session");
    let device = core
        .device(&session, crate::device::DeviceAccess::CreateIfMissing)
        .await
        .expect("device");

    let target_file = device
        .root
        .join("conversations")
        .join(format!("{CONVERSATION}.age"));
    let other_id = whisp_mls::new_id();
    let other_file = device
        .root
        .join("conversations")
        .join(format!("{other_id}.age"));
    std::fs::write(&target_file, b"corrupt-state").expect("target");
    std::fs::write(&other_file, b"intact-state").expect("other");
    let identity_before = std::fs::read(device.root.join("identity.age")).expect("identity");

    let did_replace = core
        .recover_conversation(CONVERSATION.into())
        .await
        .expect("recover");
    assert!(did_replace);
    assert!(!target_file.exists(), "corrupt conversation file removed");
    assert_eq!(std::fs::read(&other_file).expect("other"), b"intact-state");
    assert_eq!(
        std::fs::read(device.root.join("identity.age")).expect("identity"),
        identity_before
    );
    assert_eq!(
        *replaced.lock().expect("log"),
        [json!({"deviceId": device.device_id, "conversationId": CONVERSATION})]
    );
}
