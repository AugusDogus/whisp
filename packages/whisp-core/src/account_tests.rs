use super::*;
use crate::{
    MediaKind, SendRequest, SessionState,
    secure_store::{keys, tests::MemoryStore},
    test_server::{MockServer, Response, core_at, sign_in},
};
use std::sync::Mutex;

const ACCOUNT_DIR: &str = "data/accounts/dXNlci0x";
const KEY: &str = "whisp.core.mls.v1.dXNlci0x";

struct Fixture {
    server: MockServer,
    root: tempfile::TempDir,
    store: MemoryStore,
    core: Arc<WhispCore>,
}

fn fixture(delete_status: u16) -> Fixture {
    let devices: Arc<Mutex<Vec<String>>> = Arc::default();
    let server = {
        let devices = Arc::clone(&devices);
        MockServer::start(move |request| match request.path.as_str() {
            "/api/trpc/mls.register" => {
                let id = request.input()["deviceId"]
                    .as_str()
                    .unwrap_or("")
                    .to_owned();
                devices.lock().expect("devices").push(id);
                Response::trpc(json!({"ok": true}), None)
            }
            "/api/trpc/mls.publish" | "/api/trpc/mls.revoke" => {
                Response::trpc(json!({"ok": true}), None)
            }
            "/api/trpc/mls.inventory" | "/api/trpc/mls.retainedKeys" => {
                Response::trpc(json!([]), None)
            }
            "/api/trpc/mls.devices" => {
                let mut rows = vec![json!({"id": "11111111-1111-4111-8111-111111111111",
                    "name": null, "userId": "user-1", "signatureKey": "k",
                    "createdAt": "2023-01-01T00:00:00.000Z", "revokedAt": null})];
                for id in devices.lock().expect("devices").iter() {
                    rows.push(json!({"id": id, "name": "Test device", "userId": "user-1",
                        "signatureKey": "k", "createdAt": "2024-01-01T00:00:00.000Z",
                        "revokedAt": null}));
                }
                let meta: serde_json::Map<String, Value> = (0..rows.len())
                    .map(|i| (format!("{i}.createdAt"), json!(["Date"])))
                    .collect();
                Response::trpc(Value::Array(rows), Some(json!({"values": meta})))
            }
            "/api/trpc/auth.deleteAccount" => {
                if delete_status == 200 {
                    Response::trpc(json!({"success": true}), None)
                } else {
                    Response::trpc_error(delete_status, "internal")
                }
            }
            _ => Response::json(404, &Value::Null),
        })
    };
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    sign_in(&store);
    let core = core_at(&server, root.path(), &store);
    Fixture {
        server,
        root,
        store,
        core,
    }
}

impl Fixture {
    async fn queue_whisp(&self) -> String {
        let capture = self.root.path().join("capture.jpg");
        fs::write(&capture, b"jpeg").expect("capture");
        self.core
            .enqueue_send(SendRequest {
                source_path: capture.to_string_lossy().into_owned(),
                media_kind: MediaKind::Photo,
                recipient_ids: vec!["u2".into()],
            })
            .await
            .expect("enqueue")
    }

    fn key(&self) -> Option<Vec<u8>> {
        self.store.values.lock().expect("values").get(KEY).cloned()
    }
}

#[tokio::test]
async fn devices_mark_this_install_and_refuse_revoking_it() {
    let f = fixture(200);
    let current = f.core.prepare_device().await.expect("prepare").device_id;
    let devices = f.core.devices().await.expect("devices");
    assert_eq!(
        devices
            .iter()
            .map(|d| (d.id.as_str(), d.is_current, d.name.as_deref()))
            .collect::<Vec<_>>(),
        [
            ("11111111-1111-4111-8111-111111111111", false, None),
            (current.as_str(), true, Some("Test device")),
        ]
    );
    assert!(matches!(
        f.core.revoke_device(current).await,
        Err(CoreError::InvalidInput { field, .. }) if field == "device_id"
    ));
    assert!(matches!(
        f.core.revoke_device("not-a-uuid".into()).await,
        Err(CoreError::InvalidInput { .. })
    ));
    f.core
        .revoke_device("11111111-1111-4111-8111-111111111111".into())
        .await
        .expect("revoke");
    let revoke = f
        .server
        .requests()
        .into_iter()
        .find(|r| r.path == "/api/trpc/mls.revoke")
        .expect("revoke request");
    assert_eq!(
        revoke.input(),
        json!({"deviceId": "11111111-1111-4111-8111-111111111111"})
    );
}

#[tokio::test]
async fn reset_requires_the_previewed_device_then_replaces_it() {
    let f = fixture(200);
    let old = f.core.prepare_device().await.expect("prepare").device_id;
    f.queue_whisp().await;
    let old_key = f.key();
    let preview = f.core.encryption_reset_preview().await.expect("preview");
    assert_eq!(
        preview,
        EncryptionResetPreview {
            device_id: Some(old.clone()),
            unsent_whisps: 1
        }
    );
    // A stale confirmation deletes nothing.
    assert!(matches!(
        f.core.reset_encryption(None).await,
        Err(CoreError::AccountChanged { .. })
    ));
    assert_eq!(f.key(), old_key);
    assert_eq!(f.core.outbox().await.expect("outbox").len(), 1);

    let fresh = f
        .core
        .reset_encryption(preview.device_id)
        .await
        .expect("reset");
    assert_ne!(fresh.device_id, old);
    assert_ne!(f.key(), old_key, "a new storage key");
    assert_eq!(f.core.outbox.latest(), Some(Vec::new()));
    let routes: Vec<(String, Value)> = f
        .server
        .requests()
        .into_iter()
        .filter(|r| r.path == "/api/trpc/mls.revoke" || r.path == "/api/trpc/mls.register")
        .map(|r| (r.path.clone(), r.input()["deviceId"].clone()))
        .collect();
    assert_eq!(
        routes,
        [
            ("/api/trpc/mls.register".into(), json!(old)),
            ("/api/trpc/mls.revoke".into(), json!(old)),
            ("/api/trpc/mls.register".into(), json!(fresh.device_id)),
        ]
    );
}

#[tokio::test]
async fn delete_account_wipes_local_state_only_after_the_server_confirms() {
    let failing = fixture(500);
    failing.core.prepare_device().await.expect("prepare");
    failing.core.restore_session().await.expect("restore");
    assert!(matches!(
        failing.core.delete_account().await,
        Err(CoreError::Server { status: 500, .. })
    ));
    assert!(failing.root.path().join(ACCOUNT_DIR).join("mls").is_dir());
    assert!(failing.key().is_some());
    assert!(matches!(
        failing.core.session_state(),
        SessionState::SignedIn { .. }
    ));

    let f = fixture(200);
    f.core.prepare_device().await.expect("prepare");
    f.queue_whisp().await;
    f.core.restore_session().await.expect("restore");
    f.core.delete_account().await.expect("delete");
    assert!(!f.root.path().join(ACCOUNT_DIR).exists());
    assert!(f.store.values.lock().expect("values").is_empty());
    assert!(
        !f.store
            .values
            .lock()
            .expect("values")
            .contains_key(keys::SESSION)
    );
    assert_eq!(f.core.session_state(), SessionState::SignedOut);
    assert_eq!(f.core.outbox.latest(), Some(Vec::new()));
    assert_eq!(f.core.delete_account().await, Err(CoreError::NotSignedIn));
}
