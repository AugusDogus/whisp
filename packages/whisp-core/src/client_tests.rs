use super::*;
use crate::{
    MediaKind,
    config::tests::config,
    listeners::tests::Recorder,
    secure_store::tests::MemoryStore,
    session::{
        StoredSession,
        tests::{account, session},
    },
};

fn core(root: &Path, store: &MemoryStore) -> Arc<WhispCore> {
    WhispCore::new(config(root), Box::new(store.clone())).expect("core")
}

fn store_session(store: &MemoryStore, stored: &StoredSession) {
    store.values.lock().expect("values").insert(
        keys::SESSION.into(),
        serde_json::to_vec(stored).expect("encode"),
    );
}

fn far_future_ms() -> u64 {
    crate::session::unix_ms(SystemTime::now()) + 86_400_000
}

#[test]
fn constructor_rejects_invalid_config_without_io() {
    let root = tempfile::tempdir().expect("temp dir");
    let mut invalid = config(root.path());
    invalid.app_data_dir = "relative".into();
    assert!(matches!(
        WhispCore::new(invalid, Box::new(MemoryStore::default())),
        Err(CoreError::InvalidInput { .. })
    ));
    let store = MemoryStore::default();
    *store.locked.lock().expect("lock flag") = true;
    let core = core(root.path(), &store);
    assert_eq!(core.session_state(), SessionState::Unknown);
    assert!(
        !root.path().join("data").exists(),
        "construction must not touch the file system"
    );
}

#[tokio::test]
async fn restore_session_publishes_signed_in_for_a_live_cookie() {
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    store_session(
        &store,
        &session("__Secure-better-auth.session_token", Some(far_future_ms())),
    );
    let core = core(root.path(), &store);
    let recorder = Arc::new(Recorder::default());
    let _subscription = core.subscribe_session(Box::new(Arc::clone(&recorder)));
    let expected = SessionState::SignedIn { account: account() };
    assert_eq!(core.restore_session().await, Ok(expected.clone()));
    assert_eq!(core.session_state(), expected);
    assert_eq!(recorder.seen(), [SessionState::Unknown, expected]);
}

#[tokio::test]
async fn restore_session_without_a_stored_session_is_signed_out() {
    let root = tempfile::tempdir().expect("temp dir");
    let core = core(root.path(), &MemoryStore::default());
    assert_eq!(core.restore_session().await, Ok(SessionState::SignedOut));
}

#[tokio::test]
async fn restore_session_discards_an_expired_session() {
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    store_session(&store, &session("better-auth.session_token", Some(1)));
    let core = core(root.path(), &store);
    assert_eq!(core.restore_session().await, Ok(SessionState::SignedOut));
    assert!(store.values.lock().expect("values").is_empty());
}

#[tokio::test]
async fn restore_session_while_locked_keeps_state_unknown() {
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    store_session(&store, &session("better-auth.session_token", None));
    *store.locked.lock().expect("lock flag") = true;
    let core = core(root.path(), &store);
    assert_eq!(
        core.restore_session().await,
        Err(CoreError::ProtectedDataUnavailable)
    );
    assert_eq!(core.session_state(), SessionState::Unknown);
}

#[tokio::test]
async fn restore_session_reports_an_unreadable_session_without_deleting_it() {
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    store
        .values
        .lock()
        .expect("values")
        .insert(keys::SESSION.into(), b"{not json".to_vec());
    let core = core(root.path(), &store);
    assert!(matches!(
        core.restore_session().await,
        Err(CoreError::Storage { .. })
    ));
    assert_eq!(core.session_state(), SessionState::Unknown);
    assert!(
        store
            .values
            .lock()
            .expect("values")
            .contains_key(keys::SESSION)
    );
}

#[tokio::test]
async fn sign_out_clears_the_session_and_publishes_signed_out() {
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    store_session(&store, &session("better-auth.session_token", None));
    let core = core(root.path(), &store);
    core.restore_session().await.expect("restore");
    core.sign_out().await.expect("sign out");
    assert_eq!(core.session_state(), SessionState::SignedOut);
    assert!(store.values.lock().expect("values").is_empty());
    assert_eq!(core.restore_session().await, Ok(SessionState::SignedOut));
}

#[tokio::test]
async fn signed_out_operations_fail_typed_without_side_effects() {
    let root = tempfile::tempdir().expect("temp dir");
    let core = core(root.path(), &MemoryStore::default());
    let id = || "1b4e28ba-2fa1-41d2-883f-0016d3cca427".to_owned();
    let capture = root.path().join("capture.jpg");
    fs::write(&capture, b"jpeg").expect("capture");
    let send = SendRequest {
        source_path: capture.to_string_lossy().into_owned(),
        media_kind: MediaKind::Photo,
        recipient_ids: vec!["friend".into()],
    };
    let results = [
        core.current_account().await.err(),
        core.prepare_device().await.err(),
        core.friends().await.err(),
        core.enqueue_send(send).await.err(),
        core.outbox().await.err(),
        core.retry_send(id()).await.err(),
        core.advance_send(id()).await.err(),
        core.report_send_interruption(id(), SendInterruption::Transfer)
            .await
            .err(),
        core.refresh_inbox().await.err(),
        core.open_whisp(id()).await.err(),
    ];
    for result in results {
        assert_eq!(result, Some(CoreError::NotSignedIn));
    }
    assert!(matches!(
        core.acknowledge_viewed(id()).await,
        Err(CoreError::NotFound { .. })
    ));
    assert_eq!(core.release_whisp(id()).await, Ok(()));
    assert!(!root.path().join("data").exists());
    assert_eq!(core.session_state(), SessionState::Unknown);
}

#[tokio::test]
async fn enqueue_send_validates_requests_before_any_work() {
    let root = tempfile::tempdir().expect("temp dir");
    let core = core(root.path(), &MemoryStore::default());
    let request = |source: &str, recipients: Vec<String>| SendRequest {
        source_path: source.into(),
        media_kind: MediaKind::Video,
        recipient_ids: recipients,
    };
    for (invalid, field) in [
        (request("capture.mp4", vec!["a".into()]), "source_path"),
        (request("/tmp/capture.mp4", Vec::new()), "recipient_ids"),
        (
            request("/tmp/capture.mp4", vec![String::new()]),
            "recipient_ids",
        ),
        (
            request("/tmp/capture.mp4", vec!["a".into(); 101]),
            "recipient_ids",
        ),
    ] {
        match core.enqueue_send(invalid).await {
            Err(CoreError::InvalidInput { field: actual, .. }) => assert_eq!(actual, field),
            other => panic!("expected InvalidInput for {field}, got {other:?}"),
        }
    }
}

#[test]
fn record_transfer_result_validates_the_tag() {
    let root = tempfile::tempdir().expect("temp dir");
    let core = core(root.path(), &MemoryStore::default());
    assert!(matches!(
        core.record_transfer_result("../escape".into(), TransferOutcome::TransportError),
        Err(CoreError::InvalidInput { .. })
    ));
    let tag = "6f0f8a4e-5d0b-4c51-9a55-0d6f3c1f2a10.1b4e28ba-2fa1-41d2-883f-0016d3cca427";
    core.record_transfer_result(tag.into(), TransferOutcome::Completed { http_status: 204 })
        .expect("record");
    assert!(
        root.path()
            .join("data/transfer-receipts")
            .join(format!("{tag}.json"))
            .is_file()
    );
}

#[test]
fn purge_plaintext_removes_leftovers_but_keeps_open_whisps() {
    let root = tempfile::tempdir().expect("temp dir");
    let core = core(root.path(), &MemoryStore::default());
    core.purge_plaintext().expect("missing directory is fine");
    let directory = root.path().join("cache/whisp-plaintext");
    fs::create_dir_all(directory.join("nested")).expect("create");
    let leftover = directory.join("crash.jpg");
    let open = directory.join("open.mp4");
    fs::write(&leftover, b"plaintext").expect("write");
    fs::write(&open, b"plaintext").expect("write");
    core.opened
        .lock()
        .expect("opened")
        .insert("delivery".into(), OpenedRecord::pinned(open.clone()));
    core.purge_plaintext().expect("purge");
    assert!(!leftover.exists());
    assert!(!directory.join("nested").exists());
    assert!(open.exists());
}

#[test]
fn reports_the_crate_version() {
    assert_eq!(core_version(), env!("CARGO_PKG_VERSION"));
}
