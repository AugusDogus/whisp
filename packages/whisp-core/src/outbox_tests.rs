use super::*;
use crate::{
    OutboxListener, TransferOutcome,
    secure_store::tests::MemoryStore,
    test_server::{MockServer, Response, core_at, sign_in},
};
use serde_json::Value;
use std::sync::{Arc, Mutex};

const MLS_ROOT: &str = "data/accounts/dXNlci0x/mls";

struct Snapshots(Mutex<Vec<Vec<OutboxItem>>>);
impl OutboxListener for Arc<Snapshots> {
    fn on_outbox_changed(&self, items: Vec<OutboxItem>) {
        self.0.lock().expect("snapshots").push(items);
    }
}

struct Fixture {
    root: tempfile::TempDir,
    store: MemoryStore,
    server: MockServer,
    core: Arc<WhispCore>,
}

impl Fixture {
    fn new() -> Self {
        Self::with_server(MockServer::start(|request| match request.path.as_str() {
            "/api/trpc/mls.uploadStatus" => Response::trpc(json!({"status": "sent"}), None),
            _ => Response::json(404, &Value::Null),
        }))
    }

    fn with_server(server: MockServer) -> Self {
        let root = tempfile::tempdir().expect("temp dir");
        let store = MemoryStore::default();
        sign_in(&store);
        let core = core_at(&server, root.path(), &store);
        Self {
            root,
            store,
            server,
            core,
        }
    }

    fn capture(&self) -> String {
        let path = self.root.path().join("capture.jpg");
        fs::write(&path, b"private capture").expect("capture");
        path.to_string_lossy().into_owned()
    }

    async fn enqueue(&self) -> String {
        self.core
            .enqueue_send(SendRequest {
                source_path: self.capture(),
                media_kind: MediaKind::Photo,
                recipient_ids: vec!["u2".into()],
            })
            .await
            .expect("enqueue")
    }

    fn job_dir(&self, job_id: &str) -> PathBuf {
        self.root.path().join(MLS_ROOT).join("sends").join(job_id)
    }

    fn device_id(&self) -> String {
        crate::device::manifest_device_id(&self.root.path().join(MLS_ROOT))
            .expect("manifest")
            .expect("device")
    }

    /// Rewrites the encrypted journal phase, like whisp_mls's own send fixtures.
    fn set_phase(&self, job_id: &str, phase: Value) {
        let key = String::from_utf8(
            self.store.values.lock().expect("values")["whisp.core.mls.v1.dXNlci0x"].clone(),
        )
        .expect("key");
        let path = self.job_dir(job_id).join("job.age");
        let text = mls::open_local(
            mls::decode_base64(fs::read_to_string(&path).expect("journal")).expect("base64"),
            key.clone(),
        )
        .expect("open journal");
        let mut job: Value = serde_json::from_str(&text).expect("journal json");
        job["phase"] = phase;
        fs::write(
            path,
            mls::encode_base64(mls::seal_local(job.to_string(), key).expect("seal")),
        )
        .expect("write journal");
    }
}

#[tokio::test]
async fn enqueue_send_creates_a_durable_journal_and_publishes_the_outbox() {
    let f = Fixture::new();
    let snapshots = Arc::new(Snapshots(Mutex::new(Vec::new())));
    let _subscription = f.core.subscribe_outbox(Box::new(Arc::clone(&snapshots)));
    let job_id = f.enqueue().await;
    assert!(uuid::Uuid::parse_str(&job_id).is_ok());
    let dir = f.job_dir(&job_id);
    assert!(dir.join("job.age").is_file());
    assert_eq!(
        fs::read(dir.join("source")).expect("copy"),
        b"private capture"
    );
    // Native may delete its capture once enqueue returns.
    fs::remove_file(f.root.path().join("capture.jpg")).expect("remove capture");

    let items = f.core.outbox().await.expect("outbox");
    assert_eq!(items.len(), 1);
    assert_eq!(items[0].job_id, job_id);
    assert_eq!(items[0].media_kind, MediaKind::Photo);
    assert_eq!(items[0].recipient_ids, ["u2"]);
    assert_eq!(
        items[0].status,
        OutboxStatus::Sending {
            last_error: None,
            last_failure: None,
        }
    );
    assert_eq!(
        snapshots.0.lock().expect("snapshots").first(),
        Some(&items),
        "enqueue published the snapshot"
    );
    assert!(f.server.requests().is_empty(), "enqueue is local");
}

#[tokio::test]
async fn enqueue_send_requires_an_existing_source_file() {
    let f = Fixture::new();
    let missing = f.root.path().join("missing.jpg");
    let result = f
        .core
        .enqueue_send(SendRequest {
            source_path: missing.to_string_lossy().into_owned(),
            media_kind: MediaKind::Photo,
            recipient_ids: vec!["u2".into()],
        })
        .await;
    assert!(matches!(result, Err(CoreError::InvalidInput { field, .. }) if field == "source_path"));
}

#[tokio::test]
async fn advance_send_asks_native_to_compress_then_encrypts_locally() {
    let f = Fixture::new();
    let job_id = f.enqueue().await;
    let dir = f.job_dir(&job_id);
    let step = f.core.advance_send(job_id.clone()).await.expect("advance");
    assert_eq!(
        step,
        SendStep::Compress {
            media_kind: MediaKind::Photo,
            source_path: dir.join("source").to_string_lossy().into_owned(),
            output_path: dir.join("compressed").to_string_lossy().into_owned(),
        }
    );
    fs::write(dir.join("compressed"), b"jpeg bytes").expect("compressed");
    // Compressed -> Encrypt checkpoint, then encryption (both local).
    assert_eq!(
        f.core.advance_send(job_id.clone()).await,
        Ok(SendStep::Continue)
    );
    assert_eq!(
        f.core.advance_send(job_id.clone()).await,
        Ok(SendStep::Continue)
    );
    assert!(dir.join("ciphertext.age").is_file());
}

#[tokio::test]
async fn worker_calls_validate_and_report_missing_jobs() {
    let f = Fixture::new();
    f.enqueue().await;
    assert!(matches!(
        f.core.advance_send("../etc".into()).await,
        Err(CoreError::InvalidInput { .. })
    ));
    assert!(matches!(
        f.core
            .advance_send("1b4e28ba-2fa1-41d2-883f-0016d3cca427".into())
            .await,
        Err(CoreError::NotFound { .. })
    ));
}

#[tokio::test]
async fn compression_failure_blocks_until_the_user_retries() {
    let f = Fixture::new();
    let job_id = f.enqueue().await;
    let step = f
        .core
        .report_send_interruption(job_id.clone(), SendInterruption::Compression)
        .await
        .expect("interrupt");
    assert!(matches!(step, SendStep::Blocked { .. }), "{step:?}");
    assert!(matches!(
        f.core.outbox().await.expect("outbox")[0].status,
        OutboxStatus::Blocked {
            failure: FailureReason::Compression,
            ..
        }
    ));
    assert!(matches!(
        f.core.advance_send(job_id.clone()).await,
        Ok(SendStep::Blocked { .. })
    ));
    f.core.retry_send(job_id.clone()).await.expect("retry");
    assert!(matches!(
        f.core.advance_send(job_id).await,
        Ok(SendStep::Compress { .. })
    ));
}

#[tokio::test]
async fn a_successful_transfer_receipt_confirms_delivery() {
    let f = Fixture::new();
    let job_id = f.enqueue().await;
    f.set_phase(
        &job_id,
        json!({"stage": "upload", "url": "https://upload.test/x"}),
    );
    let tag = format!("{}.{job_id}", f.device_id());
    f.core
        .record_transfer_result(tag.clone(), TransferOutcome::Completed { http_status: 200 })
        .expect("receipt");
    // Receipt -> Confirm; uploadStatus says sent -> Sent checkpoint.
    assert_eq!(
        f.core.advance_send(job_id.clone()).await,
        Ok(SendStep::Continue)
    );
    assert!(
        !f.root
            .path()
            .join("data/transfer-receipts")
            .join(format!("{tag}.json"))
            .exists(),
        "receipt consumed"
    );
    let status = f
        .server
        .requests()
        .into_iter()
        .find(|r| r.path == "/api/trpc/mls.uploadStatus")
        .expect("delivery confirmation");
    assert_eq!(status.input(), json!({"draftId": job_id}));
    assert_eq!(
        f.core.advance_send(job_id.clone()).await,
        Ok(SendStep::Sent)
    );
    let sent = &f.core.outbox().await.expect("outbox")[0];
    assert_eq!(sent.status, OutboxStatus::Sent);
    assert!(
        sent.recipients
            .iter()
            .all(|r| r.status == RecipientStatus::Delivered),
        "{sent:?}"
    );
    f.core.dismiss_send(job_id.clone()).await.expect("dismiss");
    assert!(!f.job_dir(&job_id).exists());
    assert_eq!(f.core.outbox().await, Ok(Vec::new()));
}

#[tokio::test]
async fn a_failed_transfer_receipt_schedules_a_retry() {
    let f = Fixture::new();
    let job_id = f.enqueue().await;
    f.set_phase(
        &job_id,
        json!({"stage": "upload", "url": "https://upload.test/x"}),
    );
    let tag = format!("{}.{job_id}", f.device_id());
    f.core
        .record_transfer_result(tag, TransferOutcome::Completed { http_status: 503 })
        .expect("receipt");
    assert!(matches!(
        f.core.advance_send(job_id.clone()).await,
        Ok(SendStep::RetryLater { .. })
    ));
    assert!(matches!(
        &f.core.outbox().await.expect("outbox")[0].status,
        OutboxStatus::Sending {
            last_error: Some(_),
            // whisp_mls reports an interrupted transfer as a connection problem.
            last_failure: Some(FailureReason::Offline),
        }
    ));
}

/// Refuses the stored session; `new.sig` signs in `user-1`, `other.sig` `user-2`.
fn server_after_revocation() -> MockServer {
    MockServer::start(|request| {
        let cookie = request.header("cookie").unwrap_or_default();
        let user = if cookie.contains("session_token=new.sig") {
            Some("user-1")
        } else if cookie.contains("session_token=other.sig") {
            Some("user-2")
        } else {
            None
        };
        match (request.path.as_str(), user) {
            ("/api/auth/get-session", Some(id)) => {
                Response::json(200, &json!({"user": {"id": id, "name": id}}))
            }
            ("/api/auth/sign-out", _) => Response::json(200, &json!({"success": true})),
            ("/api/trpc/mls.uploadStatus", Some(_)) => {
                Response::trpc(json!({"status": "sent"}), None)
            }
            ("/api/trpc/mls.uploadStatus", None) => Response::trpc_error(401, "UNAUTHORIZED"),
            _ => Response::json(404, &Value::Null),
        }
    })
}

#[tokio::test]
async fn a_send_refused_by_an_old_session_resumes_when_the_same_account_signs_in() {
    let f = Fixture::with_server(server_after_revocation());
    let compression = f.enqueue().await;
    f.core
        .report_send_interruption(compression.clone(), SendInterruption::Compression)
        .await
        .expect("interrupt");
    let job_id = f.enqueue().await;
    f.set_phase(&job_id, json!({"stage": "confirm"}));
    assert!(matches!(
        f.core.advance_send(job_id.clone()).await,
        Ok(SendStep::Blocked { .. })
    ));
    let status = |items: Vec<OutboxItem>, id: &str| {
        items
            .into_iter()
            .find(|item| item.job_id == id)
            .expect("job")
            .status
    };
    assert!(matches!(
        status(f.core.outbox().await.expect("outbox"), &job_id),
        OutboxStatus::Blocked {
            failure: FailureReason::SignedOut,
            ..
        }
    ));
    f.core.sign_out().await.expect("sign out");

    // Another account neither sees nor changes the paused send.
    let journal = f.job_dir(&job_id).join("job.age");
    let paused = fs::read(&journal).expect("journal");
    f.core
        .sign_in_with_dev_session("other.sig".into())
        .await
        .expect("other account");
    assert_eq!(f.core.outbox().await, Ok(Vec::new()));
    assert_eq!(fs::read(&journal).expect("journal"), paused);
    f.core.sign_out().await.expect("sign out");

    f.core
        .sign_in_with_dev_session("new.sig".into())
        .await
        .expect("same account");
    let items = f.core.outbox().await.expect("outbox");
    assert_eq!(
        status(items.clone(), &job_id),
        OutboxStatus::Sending {
            last_error: None,
            last_failure: None,
        }
    );
    assert!(
        matches!(
            status(items, &compression),
            OutboxStatus::Blocked {
                failure: FailureReason::Compression,
                ..
            }
        ),
        "only the refused session is resolved by signing in"
    );
    assert_eq!(
        f.core.advance_send(job_id.clone()).await,
        Ok(SendStep::Continue)
    );
    assert_eq!(f.core.advance_send(job_id).await, Ok(SendStep::Sent));
}

#[test]
fn upload_steps_carry_a_complete_multipart_body() {
    let dir = tempfile::tempdir().expect("temp dir");
    let job = "1b4e28ba-2fa1-41d2-883f-0016d3cca427";
    let ciphertext = dir.path().join("ciphertext.age");
    fs::write(&ciphertext, b"age-ciphertext").expect("ciphertext");
    let tag = TransferTag {
        device_id: uuid::Uuid::parse_str("6f0f8a4e-5d0b-4c51-9a55-0d6f3c1f2a10").expect("uuid"),
        job_id: uuid::Uuid::parse_str(job).expect("uuid"),
    };
    let step = mls::SendStep::Upload {
        transfer: mls::SendUpload {
            id: job.into(),
            url: "https://upload.test/presigned".into(),
            file: ciphertext.to_string_lossy().into_owned(),
        },
    };
    let SendStep::Upload { transfer } = step_for_native(step, &tag).expect("step") else {
        panic!("expected an upload step");
    };
    assert_eq!(
        transfer.tag,
        format!("6f0f8a4e-5d0b-4c51-9a55-0d6f3c1f2a10.{job}")
    );
    assert_eq!(transfer.method, "PUT");
    assert_eq!(transfer.url, "https://upload.test/presigned");
    assert_eq!(
        transfer.headers,
        [
            HttpHeader {
                name: "Content-Type".into(),
                value: format!("multipart/form-data; boundary=whisp-{job}"),
            },
            HttpHeader {
                name: "x-uploadthing-version".into(),
                value: "7.7.4".into(),
            },
        ]
    );
    assert_eq!(
        transfer.body_path,
        dir.path().join("multipart").to_string_lossy()
    );
    let expected = format!(
        "--whisp-{job}\r\nContent-Disposition: form-data; name=\"file\"; filename=\"{job}.age\"\r\nContent-Type: application/octet-stream\r\n\r\nage-ciphertext\r\n--whisp-{job}--\r\n"
    );
    assert_eq!(
        fs::read_to_string(&transfer.body_path).expect("body"),
        expected
    );
    assert_eq!(
        fs::read_dir(dir.path()).expect("list").count(),
        2,
        "no partial files"
    );
}

#[tokio::test]
async fn an_outbox_snapshot_from_a_previous_account_is_not_published() {
    let f = Fixture::new();
    f.enqueue().await;
    let epoch = f.core.account_epoch();
    let (session, _, config) = f
        .core
        .send_device(DeviceAccess::Existing)
        .await
        .expect("device");
    f.core.signed_out();
    assert!(matches!(
        f.core
            .publish_outbox(epoch, &session.account.id, config)
            .await,
        Err(CoreError::AccountChanged { .. })
    ));
    assert_eq!(f.core.outbox.latest(), Some(Vec::new()));
}

#[test]
fn outbox_items_report_each_recipient_and_the_stable_failure_reason() {
    let status = |status, delivered: &[&str], reason| mls::SendJobStatus {
        id: "job".into(),
        kind: mls::MediaKind::Photo,
        recipients: vec!["ready".into(), "outdated".into()],
        group_id: None,
        status,
        error: Some("diagnostic".into()),
        reason,
        created_at: 0,
        delivered: delivered.iter().map(|id| (*id).to_owned()).collect(),
    };
    let recipients = |item: &OutboxItem| -> Vec<RecipientStatus> {
        item.recipients.iter().map(|r| r.status).collect()
    };

    let partial = outbox_item(status(mls::SendStatus::Sent, &["ready"], None));
    assert_eq!(partial.status, OutboxStatus::Sent);
    assert_eq!(
        partial.recipients,
        [
            RecipientDelivery {
                user_id: "ready".into(),
                status: RecipientStatus::Delivered
            },
            RecipientDelivery {
                user_id: "outdated".into(),
                status: RecipientStatus::Skipped
            },
        ]
    );

    let paused = outbox_item(status(
        mls::SendStatus::Blocked,
        &[],
        Some(mls::SendReason::SharingRestricted),
    ));
    assert_eq!(
        paused.status,
        OutboxStatus::Blocked {
            reason: "diagnostic".into(),
            failure: FailureReason::SharingRestricted,
        }
    );
    assert_eq!(
        recipients(&paused),
        [RecipientStatus::Pending, RecipientStatus::Pending]
    );

    let unreachable = outbox_item(status(
        mls::SendStatus::Failed,
        &[],
        Some(mls::SendReason::RecipientUpdateRequired),
    ));
    assert_eq!(
        unreachable.status,
        OutboxStatus::Failed {
            reason: "diagnostic".into(),
            failure: FailureReason::RecipientUpdateRequired,
        }
    );
    assert_eq!(
        recipients(&unreachable),
        [RecipientStatus::Skipped, RecipientStatus::Skipped]
    );
}
