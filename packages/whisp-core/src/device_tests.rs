use super::*;
use crate::{
    secure_store::tests::MemoryStore,
    test_server::{MockServer, Response, SESSION_COOKIE, core_at, sign_in},
};
use std::sync::Mutex;

fn mls_server(inventory: Arc<Mutex<Vec<String>>>, retained: Vec<String>) -> MockServer {
    MockServer::start(move |request| match request.path.as_str() {
        "/api/trpc/mls.register" | "/api/trpc/mls.publish" => {
            Response::trpc(json!({"ok": true}), None)
        }
        "/api/trpc/mls.inventory" => {
            Response::trpc(json!(*inventory.lock().expect("inventory")), None)
        }
        "/api/trpc/mls.retainedKeys" => Response::trpc(json!(retained), None),
        _ => Response::json(404, &Value::Null),
    })
}

fn account_root(root: &Path) -> PathBuf {
    // base64url("user-1") without padding.
    root.join("data/accounts/dXNlci0x/mls")
}

#[tokio::test]
async fn prepare_device_creates_registers_and_publishes_key_packages() {
    let inventory = Arc::new(Mutex::new(Vec::new()));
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

    // retainedKeys and inventory run concurrently, so compare as a set.
    let mut routes = server.routes();
    routes[1..3].sort();
    assert_eq!(
        routes,
        [
            "POST /api/trpc/mls.register",
            "GET /api/trpc/mls.inventory",
            "GET /api/trpc/mls.retainedKeys",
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
    let publish = requests
        .iter()
        .find(|r| r.path == "/api/trpc/mls.publish")
        .expect("publish");
    let input = publish.input();
    assert_eq!(input["deviceId"], json!(info.device_id));
    let packages = input["packages"].as_array().expect("packages");
    assert_eq!(packages.len(), 32);
    for package in packages {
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

    // Healthy inventory: no new packages, and registration is not repeated.
    *inventory.lock().expect("inventory") = (0..16).map(|_| new_id()).collect();
    let again = core.prepare_device().await.expect("prepare again");
    assert_eq!(again, info);
    let routes = server.routes();
    assert_eq!(
        routes[4..]
            .iter()
            .filter(|r| r.contains("register") || r.contains("publish"))
            .count(),
        0,
        "{routes:?}"
    );
}

#[tokio::test]
async fn key_package_cleanup_keeps_retained_and_recent_private_keys() {
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    sign_in(&store);
    let server = mls_server(
        Arc::new(Mutex::new((0..16).map(|_| new_id()).collect())),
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
    let server = mls_server(Arc::new(Mutex::new(Vec::new())), Vec::new());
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
