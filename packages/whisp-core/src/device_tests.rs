use super::*;
use crate::{
    secure_store::tests::MemoryStore,
    test_server::{MockServer, Response, SESSION_COOKIE, core_at, sign_in},
};
use std::sync::Mutex;

/// Unclaimed KeyPackage IDs the mock server reports, per suite.
#[derive(Default)]
struct Inventory {
    classical: Vec<String>,
    post_quantum: Vec<String>,
}

fn healthy() -> Vec<String> {
    (0..16).map(|_| new_id()).collect()
}

fn mls_server(inventory: Arc<Mutex<Inventory>>, retained: Vec<String>) -> MockServer {
    MockServer::start(move |request| match request.path.as_str() {
        "/api/trpc/mls.register" | "/api/trpc/mls.publish" => {
            Response::trpc(json!({"ok": true}), None)
        }
        "/api/trpc/mls.inventory" => {
            let inventory = inventory.lock().expect("inventory");
            match request.input()["ciphersuite"].as_u64() {
                Some(1) => Response::trpc(json!(inventory.classical), None),
                Some(79) => Response::trpc(json!(inventory.post_quantum), None),
                _ => Response::trpc_error(400, "inventory needs an explicit ciphersuite"),
            }
        }
        "/api/trpc/mls.retainedKeys" => Response::trpc(json!(retained), None),
        _ => Response::json(404, &Value::Null),
    })
}

/// MLSMessage(KeyPackage) puts the KeyPackage cipher_suite at bytes 6..8.
fn key_package_codepoint(data: &Value) -> u16 {
    let bytes = decode_base64(data.as_str().expect("data").into()).expect("base64");
    assert_eq!(&bytes[..6], &[0, 1, 0, 5, 0, 1]);
    u16::from_be_bytes([bytes[6], bytes[7]])
}

/// The `mls.publish` inputs so far, in order.
fn publishes(server: &MockServer) -> Vec<Value> {
    server
        .requests()
        .iter()
        .filter(|r| r.path == "/api/trpc/mls.publish")
        .map(|r| r.input())
        .collect()
}

fn account_root(root: &Path) -> PathBuf {
    // base64url("user-1") without padding.
    root.join("data/accounts/dXNlci0x/mls")
}

#[tokio::test]
async fn prepare_device_creates_registers_and_publishes_key_packages_for_both_suites() {
    let inventory = Arc::new(Mutex::new(Inventory::default()));
    let server = mls_server(Arc::clone(&inventory), Vec::new());
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    sign_in(&store);
    let core = core_at(&server, root.path(), &store);

    let info = core.prepare_device().await.expect("prepare");
    let mls_root = account_root(root.path());
    assert_eq!(
        manifest_device_id(&mls_root).expect("manifest"),
        Some(info.device_id.clone())
    );
    let key = store.values.lock().expect("values")["whisp.core.mls.v1.dXNlci0x"].clone();
    let device = Device {
        user_id: "user-1".into(),
        device_id: info.device_id.clone(),
        root: mls_root.clone(),
        storage_key: String::from_utf8(key).expect("utf8 key"),
    };
    let signature_key = encode_base64(
        device
            .restore_identity()
            .expect("identity")
            .signature_key()
            .expect("key"),
    );

    // retainedKeys and both inventories run concurrently, so compare as a set.
    let mut routes = server.routes();
    routes[1..4].sort();
    assert_eq!(
        routes,
        [
            "POST /api/trpc/mls.register",
            "GET /api/trpc/mls.inventory",
            "GET /api/trpc/mls.inventory",
            "GET /api/trpc/mls.retainedKeys",
            "POST /api/trpc/mls.publish",
            "POST /api/trpc/mls.publish",
        ]
    );
    let requests = server.requests();
    let register = requests
        .iter()
        .find(|r| r.path == "/api/trpc/mls.register")
        .expect("register");
    assert_eq!(
        register.input(),
        json!({"deviceId": info.device_id, "signatureKey": signature_key, "name": "Test device"})
    );
    assert_eq!(register.header("cookie"), Some(SESSION_COOKIE));
    let mut inventories: Vec<Value> = requests
        .iter()
        .filter(|r| r.path == "/api/trpc/mls.inventory")
        .map(|r| r.input())
        .collect();
    inventories.sort_by_key(|input| input["ciphersuite"].as_u64());
    assert_eq!(
        inventories,
        [
            json!({"deviceId": info.device_id, "ciphersuite": 1}),
            json!({"deviceId": info.device_id, "ciphersuite": 79}),
        ]
    );

    // Classical first, so the device stays reachable from classical
    // conversations even if the post-quantum publication fails.
    let published = publishes(&server);
    for (input, codepoint) in published.iter().zip([0x0001, 0x004F]) {
        assert_eq!(input["deviceId"], json!(info.device_id));
        let packages = input["packages"].as_array().expect("packages");
        assert_eq!(packages.len(), 32);
        for package in packages {
            assert_eq!(package["ciphersuite"], json!(codepoint));
            assert_eq!(key_package_codepoint(&package["data"]), codepoint);
            let id = package["id"].as_str().expect("id");
            assert!(uuid::Uuid::parse_str(id).is_ok());
            assert!(
                mls_root
                    .join("packages")
                    .join(format!("{id}.age"))
                    .is_file(),
                "private half is durable before publication"
            );
        }
    }

    // Healthy inventories: no new packages, and registration is not repeated.
    *inventory.lock().expect("inventory") = Inventory {
        classical: healthy(),
        post_quantum: healthy(),
    };
    let again = core.prepare_device().await.expect("prepare again");
    assert_eq!(again, info);
    let routes = server.routes();
    assert_eq!(
        routes[6..]
            .iter()
            .filter(|r| r.contains("register") || r.contains("publish"))
            .count(),
        0,
        "{routes:?}"
    );
}

#[tokio::test]
async fn a_device_with_only_classical_keys_tops_up_post_quantum_keys_that_join_pq_groups() {
    // A device published by a pre-PQ build has classical keys but no PQ keys.
    let inventory = Arc::new(Mutex::new(Inventory {
        classical: healthy(),
        post_quantum: Vec::new(),
    }));
    let server = mls_server(Arc::clone(&inventory), Vec::new());
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    sign_in(&store);
    let core = core_at(&server, root.path(), &store);
    let info = core.prepare_device().await.expect("prepare");

    let published = publishes(&server);
    assert_eq!(published.len(), 1, "{published:?}");
    let packages = published[0]["packages"].as_array().expect("packages");
    assert_eq!(packages.len(), 32);
    assert!(packages.iter().all(|p| p["ciphersuite"] == json!(79)));

    // The private half the native send path restores joins a PQ group.
    let key = store.values.lock().expect("values")["whisp.core.mls.v1.dXNlci0x"].clone();
    let storage_key = String::from_utf8(key).expect("utf8 key");
    let package = &packages[0];
    let private = fs::read_to_string(
        account_root(root.path())
            .join("packages")
            .join(format!("{}.age", package["id"].as_str().expect("id"))),
    )
    .expect("private half");
    let joiner = MlsClient::restore_state(decode_base64(private).expect("base64"), storage_key)
        .expect("restore");
    let creator = MlsClient::new(new_id()).expect("creator");
    creator
        .create_group_with(b"pq".to_vec(), MlsCiphersuite::PostQuantum)
        .expect("create");
    let invitation = creator
        .add_member(decode_base64(package["data"].as_str().expect("data").into()).expect("base64"))
        .expect("add");
    joiner.join_group(invitation.welcome).expect("join");
    assert_eq!(
        joiner.ciphersuite().expect("suite"),
        MlsCiphersuite::PostQuantum
    );
    assert_eq!(
        joiner
            .members()
            .expect("members")
            .iter()
            .filter(|m| m.device_id == info.device_id)
            .count(),
        1
    );
}

#[tokio::test]
async fn key_package_cleanup_keeps_retained_and_recent_private_keys() {
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    sign_in(&store);
    let server = mls_server(
        Arc::new(Mutex::new(Inventory {
            classical: healthy(),
            post_quantum: healthy(),
        })),
        vec!["retained".into()],
    );
    let core = core_at(&server, root.path(), &store);
    core.prepare_device().await.expect("first prepare");
    let packages = account_root(root.path()).join("packages");
    let two_hours_ago = SystemTime::now() - Duration::from_secs(7_200);
    for name in ["stale.age", "retained.age", "fresh.age"] {
        let file = fs::File::create(packages.join(name)).expect("create");
        if name != "fresh.age" {
            file.set_modified(two_hours_ago).expect("mtime");
        }
    }
    core.prepare_device().await.expect("second prepare");
    let mut remaining: Vec<String> = fs::read_dir(&packages)
        .expect("list")
        .map(|e| e.expect("entry").file_name().to_string_lossy().into_owned())
        .collect();
    remaining.sort();
    assert_eq!(remaining, ["fresh.age", "retained.age"]);
}

#[tokio::test]
async fn a_missing_storage_key_never_replaces_an_existing_identity() {
    let server = mls_server(Arc::default(), Vec::new());
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    sign_in(&store);
    let core = core_at(&server, root.path(), &store);
    let info = core.prepare_device().await.expect("prepare");
    store
        .values
        .lock()
        .expect("values")
        .remove("whisp.core.mls.v1.dXNlci0x");
    assert!(matches!(
        core.prepare_device().await,
        Err(CoreError::Storage { .. })
    ));
    assert_eq!(
        manifest_device_id(&account_root(root.path())).expect("manifest"),
        Some(info.device_id)
    );
}

#[test]
fn account_paths_are_per_account_and_filesystem_safe() {
    let a = AccountPaths::new(Path::new("/data"), "user-1");
    let b = AccountPaths::new(Path::new("/data"), "user/2+?");
    assert_eq!(a.root, Path::new("/data/accounts/dXNlci0x/mls"));
    assert_eq!(a.storage_key_name, "whisp.core.mls.v1.dXNlci0x");
    assert_eq!(b.root, Path::new("/data/accounts/dXNlci8yKz8/mls"));
}

#[test]
fn device_labels_fit_the_servers_utf16_limit() {
    assert_eq!(device_label("Pixel 9"), "Pixel 9");
    let emoji = "\u{1F600}".repeat(60);
    let label = device_label(&emoji);
    assert_eq!(label.encode_utf16().count(), 100);
}
