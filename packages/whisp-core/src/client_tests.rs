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

/// Models the platform secure store: one call at a time, each taking `delay`
/// (Keychain and Keystore calls serialize in the platform service), counting
/// reads of the session record.
#[derive(Clone)]
struct SerializedStore {
    inner: MemoryStore,
    delay: std::time::Duration,
    busy: Arc<std::sync::Mutex<()>>,
    session_reads: Arc<std::sync::atomic::AtomicUsize>,
}

impl SerializedStore {
    fn new(inner: MemoryStore, delay: std::time::Duration) -> Self {
        Self {
            inner,
            delay,
            busy: Arc::default(),
            session_reads: Arc::default(),
        }
    }
    fn reads(&self) -> usize {
        self.session_reads.load(std::sync::atomic::Ordering::SeqCst)
    }
}

impl SecureStore for SerializedStore {
    fn get(&self, key: String) -> Result<Option<Vec<u8>>, crate::SecureStoreError> {
        let _busy = self.busy.lock().expect("busy");
        std::thread::sleep(self.delay);
        if key == keys::SESSION {
            self.session_reads
                .fetch_add(1, std::sync::atomic::Ordering::SeqCst);
        }
        self.inner.get(key)
    }
    fn set(&self, key: String, value: Vec<u8>) -> Result<(), crate::SecureStoreError> {
        let _busy = self.busy.lock().expect("busy");
        self.inner.set(key, value)
    }
    fn delete(&self, key: String) -> Result<(), crate::SecureStoreError> {
        let _busy = self.busy.lock().expect("busy");
        self.inner.delete(key)
    }
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn concurrent_operations_share_one_in_flight_session_read_and_keep_none() {
    let root = tempfile::tempdir().expect("temp dir");
    let memory = MemoryStore::default();
    store_session(
        &memory,
        &session("better-auth.session_token", Some(far_future_ms())),
    );
    let store = SerializedStore::new(memory, std::time::Duration::from_millis(20));
    let core = WhispCore::new(config(root.path()), Box::new(store.clone())).expect("core");

    let started = std::time::Instant::now();
    let handles: Vec<_> = (0..8)
        .map(|_| {
            let core = Arc::clone(&core);
            tokio::spawn(async move { core.active_session().await })
        })
        .collect();
    let mut sessions = Vec::new();
    for handle in handles {
        sessions.push(handle.await);
    }
    let elapsed = started.elapsed();
    for session in sessions {
        assert_eq!(session.expect("join").expect("session").account, account());
    }
    assert_eq!(store.reads(), 1, "concurrent callers share one read");
    println!(
        "BENCH_CORE|session_8_concurrent_reads_20ms_store_ms|{:.1}|reads={}",
        elapsed.as_secs_f64() * 1000.0,
        store.reads()
    );

    // Nothing is kept once the read completes: the next operation reads again.
    core.active_session().await.expect("session");
    assert_eq!(store.reads(), 2);
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn a_sign_out_during_an_in_flight_read_is_seen_by_every_later_operation() {
    let root = tempfile::tempdir().expect("temp dir");
    let memory = MemoryStore::default();
    store_session(
        &memory,
        &session("better-auth.session_token", Some(far_future_ms())),
    );
    let store = SerializedStore::new(memory, std::time::Duration::from_millis(60));
    let core = WhispCore::new(config(root.path()), Box::new(store.clone())).expect("core");

    let early = {
        let core = Arc::clone(&core);
        tokio::spawn(async move { core.active_session().await })
    };
    tokio::time::sleep(std::time::Duration::from_millis(10)).await;
    core.sign_out().await.expect("sign out");
    // The early read may still be in flight; later callers must not join it.
    assert_eq!(
        core.active_session().await.map(|s| s.account),
        Err(CoreError::NotSignedIn)
    );
    let _ = early.await.expect("join");
    assert_eq!(
        core.active_session().await.map(|s| s.account),
        Err(CoreError::NotSignedIn)
    );
}

/// Drives core futures the way the Android app does (see `foreign_poll`).
fn on_main(
    expected: usize,
    setup: impl FnOnce(&crate::foreign_poll::MainThread) + Send + 'static,
) -> Result<usize, String> {
    let runtime = crate::foreign_poll::runtime();
    crate::foreign_poll::run_on_main(&runtime, expected, setup).map(|names| names.len())
}

fn signed_in_core(root: &Path) -> Arc<WhispCore> {
    let memory = MemoryStore::default();
    store_session(
        &memory,
        &session("better-auth.session_token", Some(far_future_ms())),
    );
    core(root, &memory)
}

#[test]
fn concurrent_session_reads_survive_inline_main_thread_resumption() {
    let root = tempfile::tempdir().expect("temp dir");
    let core = signed_in_core(root.path());
    let accounts = Arc::new(std::sync::Mutex::new(Vec::new()));
    let seen = Arc::clone(&accounts);
    let finished = on_main(3, move |main| {
        for name in ["refresh inbox", "refresh groups", "refresh friends"] {
            let core = Arc::clone(&core);
            let seen = Arc::clone(&seen);
            main.start(name, async move {
                let account = core.active_session().await.map(|s| s.account);
                seen.lock().expect("accounts").push(account);
            });
        }
    });
    assert_eq!(finished, Ok(3));
    assert_eq!(*accounts.lock().expect("accounts"), vec![Ok(account()); 3]);
}

#[test]
fn a_lock_released_on_the_main_thread_resumes_its_waiter_without_reentry() {
    let root = tempfile::tempdir().expect("temp dir");
    let core = signed_in_core(root.path());
    let finished = on_main(2, move |main| {
        let holder = Arc::clone(&core);
        main.start("holder", async move {
            let _write = holder.session_write().await;
            // Resumed from a blocking worker, then releases on the main thread.
            let _ = blocking(|| Ok(())).await;
        });
        main.start("waiter", async move {
            drop(core.session_write().await);
        });
    });
    assert_eq!(finished, Ok(2));
}

#[test]
fn freeing_a_lock_holder_on_the_main_thread_resumes_its_waiter_without_reentry() {
    let root = tempfile::tempdir().expect("temp dir");
    let core = signed_in_core(root.path());
    let finished = on_main(1, move |main| {
        let holder = Arc::clone(&core);
        let holder = main.start("holder", async move {
            let _write = holder.session_write().await;
            std::future::pending::<()>().await;
        });
        main.start("waiter", async move {
            drop(core.session_write().await);
        });
        // A cancelled coroutine frees its future on the calling thread.
        main.free(&holder);
    });
    assert_eq!(finished, Ok(1));
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn a_read_whose_callers_all_cancel_finishes_and_keeps_no_session() {
    let root = tempfile::tempdir().expect("temp dir");
    let memory = MemoryStore::default();
    store_session(
        &memory,
        &session("better-auth.session_token", Some(far_future_ms())),
    );
    let store = SerializedStore::new(memory, std::time::Duration::from_millis(40));
    let core = WhispCore::new(config(root.path()), Box::new(store.clone())).expect("core");

    let (started, ready) = tokio::sync::oneshot::channel();
    let cancelled = {
        let core = Arc::clone(&core);
        tokio::spawn(async move {
            let read = core.active_session();
            tokio::pin!(read);
            // Poll once so the read starts, then drop it.
            assert!(futures_poll_once(read.as_mut()).await.is_none());
            let _ = started.send(());
        })
    };
    ready.await.expect("started");
    cancelled.await.expect("join");
    // The worker finishes on its own and unregisters before publishing.
    while store.reads() == 0 || core.session_reads.has_inflight() {
        tokio::task::yield_now().await;
    }
    core.active_session().await.expect("session");
    assert_eq!(store.reads(), 2, "the later operation reads storage again");
    assert!(!core.session_reads.has_inflight());
}

async fn futures_poll_once<F: std::future::Future + Unpin>(mut future: F) -> Option<F::Output> {
    std::future::poll_fn(|cx| {
        std::task::Poll::Ready(match std::pin::Pin::new(&mut future).poll(cx) {
            std::task::Poll::Ready(value) => Some(value),
            std::task::Poll::Pending => None,
        })
    })
    .await
}

#[test]
fn overlapping_requests_on_pooled_connections_survive_inline_main_thread_resumption() {
    use crate::test_server::{MockServer, Response, sign_in};
    // A connection returned to the pool on the main thread, by one call's
    // poll or by freeing a cancelled call, hands it to another call waiting
    // in the pool and wakes that call there.
    let server = MockServer::start_keep_alive(|_| {
        Response::trpc(serde_json::json!({ "status": "allowed" }), None)
    });
    let address = server
        .base_url
        .trim_start_matches("http://")
        .parse()
        .expect("server address");
    let root = tempfile::tempdir().expect("temp dir");
    let memory = MemoryStore::default();
    sign_in(&memory);
    let mut config = crate::config::tests::config(root.path());
    config.api_base_url = "http://whisp.test".into();
    let core = WhispCore::new(config, Box::new(memory)).expect("core");
    let resolver = crate::test_server::Resolver::new(address, std::time::Duration::from_secs(5));
    assert!(core.api.resolver.set(resolver).is_ok());
    let callers = 4;
    let rounds = 25;
    let results = Arc::new(std::sync::Mutex::new(Vec::new()));
    let seen = Arc::clone(&results);
    let finished = on_main(callers, move |main| {
        for name in ["camera", "friends", "groups", "profile"] {
            let caller = Arc::clone(&core);
            let seen = Arc::clone(&seen);
            main.start(name, async move {
                for _ in 0..rounds {
                    let status = caller.safety_status().await;
                    seen.lock().expect("results").push(status);
                }
            });
            let cancelled = Arc::clone(&core);
            let cancelled = main.start("cancelled", async move {
                let _ = cancelled.safety_status().await;
            });
            main.free(&cancelled);
        }
    });
    assert_eq!(finished, Ok(callers));
    let results = results.lock().expect("results");
    assert_eq!(results.len(), callers * rounds);
    assert!(
        results
            .iter()
            .all(|status| *status == Ok(crate::SafetyStatus::Allowed))
    );
}

fn counts(direct_unread: u32) -> crate::InboxCounts {
    crate::InboxCounts {
        direct_unread,
        ..crate::InboxCounts::default()
    }
}

/// Runs `work` on its own thread; `None` if it deadlocks.
fn within_seconds<T: Send + 'static>(work: impl FnOnce() -> T + Send + 'static) -> Option<T> {
    let (done, result) = std::sync::mpsc::channel();
    std::thread::spawn(move || {
        let _ = done.send(work());
    });
    result.recv_timeout(std::time::Duration::from_secs(5)).ok()
}

/// Counts listener that re-enters the core synchronously, like a Kotlin
/// `Dispatchers.Main.immediate` collector resumed inline by `trySend`.
struct Reentrant {
    core: std::sync::Weak<WhispCore>,
    seen: std::sync::Mutex<Vec<crate::InboxCounts>>,
    on_first: fn(&WhispCore),
}

impl crate::InboxCountsListener for Reentrant {
    fn on_inbox_counts_changed(&self, counts: crate::InboxCounts) {
        let first = {
            let mut seen = self.seen.lock().expect("seen");
            seen.push(counts);
            seen.len() == 1
        };
        if first && let Some(core) = self.core.upgrade() {
            (self.on_first)(&core);
        }
    }
}

fn reentrant(core: &Arc<WhispCore>, on_first: fn(&WhispCore)) -> Arc<Reentrant> {
    Arc::new(Reentrant {
        core: Arc::downgrade(core),
        seen: std::sync::Mutex::default(),
        on_first,
    })
}

#[test]
fn a_listener_may_reenter_the_account_epoch_while_a_result_is_published() {
    let root = tempfile::tempdir().expect("temp dir");
    let core = signed_in_core(root.path());
    let listener = reentrant(&core, |core| {
        let _ = core.account_epoch();
    });
    let _subscription = core.counts.subscribe(listener.clone());
    let published = within_seconds({
        let core = Arc::clone(&core);
        move || {
            let epoch = core.account_epoch();
            core.in_account(epoch, "test publication", || {
                core.counts.publish(counts(1));
                Ok(())
            })
        }
    });
    assert_eq!(published, Some(Ok(())), "the publisher deadlocked");
    assert_eq!(*listener.seen.lock().expect("seen"), [counts(1)]);
}

#[test]
fn a_sign_out_from_a_listener_is_delivered_after_the_result_and_wins() {
    let root = tempfile::tempdir().expect("temp dir");
    let core = signed_in_core(root.path());
    let listener = reentrant(&core, WhispCore::signed_out);
    let _subscription = core.counts.subscribe(listener.clone());
    let published = within_seconds({
        let core = Arc::clone(&core);
        move || {
            let epoch = core.account_epoch();
            core.in_account(epoch, "test publication", || {
                core.counts.publish(counts(1));
                Ok(())
            })
        }
    });
    assert_eq!(published, Some(Ok(())), "the publisher deadlocked");
    assert_eq!(
        *listener.seen.lock().expect("seen"),
        [counts(1), crate::InboxCounts::default()]
    );
    assert_eq!(core.session_state(), SessionState::SignedOut);
    // A result of the signed-out account is no longer published.
    let stale = core.in_account(0, "stale publication", || {
        core.counts.publish(counts(2));
        Ok(())
    });
    assert!(matches!(stale, Err(CoreError::AccountChanged { .. })));
    assert_eq!(core.counts.latest(), Some(crate::InboxCounts::default()));
}

#[test]
fn concurrent_publications_reach_listeners_in_publication_order() {
    struct Blocking {
        entered: std::sync::Mutex<Option<std::sync::mpsc::Sender<()>>>,
        resume: std::sync::Mutex<std::sync::mpsc::Receiver<()>>,
        seen: std::sync::Mutex<Vec<crate::InboxCounts>>,
    }
    impl crate::InboxCountsListener for Blocking {
        fn on_inbox_counts_changed(&self, counts: crate::InboxCounts) {
            self.seen.lock().expect("seen").push(counts);
            // Hold the first delivery until the second publication returned.
            if let Some(entered) = self.entered.lock().expect("entered").take() {
                let _ = entered.send(());
                let _ = self.resume.lock().expect("resume").recv();
            }
        }
    }
    let root = tempfile::tempdir().expect("temp dir");
    let core = signed_in_core(root.path());
    let (entered, first_delivery) = std::sync::mpsc::channel();
    let (resume, resumed) = std::sync::mpsc::channel();
    let listener = Arc::new(Blocking {
        entered: std::sync::Mutex::new(Some(entered)),
        resume: std::sync::Mutex::new(resumed),
        seen: std::sync::Mutex::default(),
    });
    let _subscription = core.counts.subscribe(listener.clone());
    let first = {
        let core = Arc::clone(&core);
        std::thread::spawn(move || core.counts.publish(counts(1)))
    };
    first_delivery
        .recv_timeout(std::time::Duration::from_secs(5))
        .expect("first delivery");
    let second = within_seconds({
        let core = Arc::clone(&core);
        move || core.counts.publish(counts(2))
    });
    assert_eq!(second, Some(()), "a publication waited for a listener");
    resume.send(()).expect("resume");
    first.join().expect("first publisher");
    assert_eq!(*listener.seen.lock().expect("seen"), [counts(1), counts(2)]);
}

/// A secure store whose writes and deletes wait for `release`.
#[derive(Clone)]
struct GatedStore {
    inner: MemoryStore,
    gate: Arc<(std::sync::Mutex<bool>, std::sync::Condvar)>,
    entered: Arc<std::sync::atomic::AtomicBool>,
}

impl GatedStore {
    fn new(inner: MemoryStore) -> Self {
        Self {
            inner,
            gate: Arc::default(),
            entered: Arc::default(),
        }
    }
    fn wait(&self) {
        self.entered
            .store(true, std::sync::atomic::Ordering::SeqCst);
        let (open, changed) = &*self.gate;
        let mut open = open.lock().expect("gate");
        while !*open {
            open = changed.wait(open).expect("gate");
        }
    }
    fn release(&self) {
        let (open, changed) = &*self.gate;
        *open.lock().expect("gate") = true;
        changed.notify_all();
    }
}

impl SecureStore for GatedStore {
    fn get(&self, key: String) -> Result<Option<Vec<u8>>, crate::SecureStoreError> {
        self.inner.get(key)
    }
    fn set(&self, key: String, value: Vec<u8>) -> Result<(), crate::SecureStoreError> {
        self.wait();
        self.inner.set(key, value)
    }
    fn delete(&self, key: String) -> Result<(), crate::SecureStoreError> {
        self.wait();
        self.inner.delete(key)
    }
}

fn second_account() -> crate::Account {
    crate::Account {
        id: "user-2".into(),
        name: "bea".into(),
        image_url: None,
        discord_username: None,
    }
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn a_sign_in_cancelled_during_its_storage_write_still_switches_accounts_coherently() {
    let root = tempfile::tempdir().expect("temp dir");
    let memory = MemoryStore::default();
    let mut stored = session("better-auth.session_token", Some(far_future_ms()));
    // Restoring an older login without a lists key would write it first.
    stored.lists_key = Some(whisp_mls::generate_storage_key());
    store_session(&memory, &stored);
    let store = GatedStore::new(memory.clone());
    let core = WhispCore::new(config(root.path()), Box::new(store.clone())).expect("core");
    core.restore_session().await.expect("restore");
    core.counts.publish(counts(3));
    let epoch = core.account_epoch();

    let mut next = session("better-auth.session_token", Some(far_future_ms()));
    next.account = second_account();
    next.lists_key = Some(whisp_mls::generate_storage_key());
    let sign_in = {
        let core = Arc::clone(&core);
        tokio::spawn(async move { core.store_session(next, crate::session::Replace::Any).await })
    };
    while !store.entered.load(std::sync::atomic::Ordering::SeqCst) {
        tokio::task::yield_now().await;
    }
    sign_in.abort();
    assert!(sign_in.await.expect_err("cancelled").is_cancelled());
    store.release();

    // The transition finishes on its own: storage, account state and the
    // published session agree on the new account.
    let deadline = std::time::Instant::now() + std::time::Duration::from_secs(5);
    while core.session_state()
        != (SessionState::SignedIn {
            account: second_account(),
        })
    {
        assert!(
            std::time::Instant::now() < deadline,
            "the sign-in never finished"
        );
        tokio::task::yield_now().await;
    }
    assert_eq!(
        core.active_session().await.map(|s| s.account),
        Ok(second_account())
    );
    assert_ne!(core.account_epoch(), epoch);
    assert_eq!(core.counts.latest(), Some(crate::InboxCounts::default()));
    assert!(
        core.lists_cache.lock().await.is_some(),
        "the new lists key is in use"
    );
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn a_sign_out_cancelled_during_its_storage_delete_still_signs_out() {
    let root = tempfile::tempdir().expect("temp dir");
    let memory = MemoryStore::default();
    let mut stored = session("better-auth.session_token", Some(far_future_ms()));
    // Restoring an older login without a lists key would write it first.
    stored.lists_key = Some(whisp_mls::generate_storage_key());
    store_session(&memory, &stored);
    let store = GatedStore::new(memory.clone());
    let core = WhispCore::new(config(root.path()), Box::new(store.clone())).expect("core");
    core.restore_session().await.expect("restore");
    core.counts.publish(counts(3));

    let key = stored.key();
    let sign_out = {
        let core = Arc::clone(&core);
        tokio::spawn(async move { core.delete_session(Some(key)).await })
    };
    while !store.entered.load(std::sync::atomic::Ordering::SeqCst) {
        tokio::task::yield_now().await;
    }
    sign_out.abort();
    assert!(sign_out.await.expect_err("cancelled").is_cancelled());
    store.release();

    let deadline = std::time::Instant::now() + std::time::Duration::from_secs(5);
    while core.session_state() != SessionState::SignedOut {
        assert!(
            std::time::Instant::now() < deadline,
            "the sign-out never finished"
        );
        tokio::task::yield_now().await;
    }
    assert_eq!(
        core.active_session().await.map(|s| s.account),
        Err(CoreError::NotSignedIn)
    );
    assert_eq!(core.counts.latest(), Some(crate::InboxCounts::default()));
    assert!(core.lists_cache.lock().await.is_none());
}
