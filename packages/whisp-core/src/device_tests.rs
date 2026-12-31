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
    cnsa: Vec<String>,
    /// `mls.lastResortKey` results (classical, post-quantum, cnsa) as superjson
    /// `{json, meta}`; `None` answers 404 like a server without the procedure.
    last_resort: Option<[Value; 3]>,
    /// `mls.capabilities` answers 404, like a server rolled back to before
    /// post-quantum support.
    classical_only_server: bool,
}

/// A last-resort key result expiring `days` from now.
fn last_resort_key(days: i64) -> Value {
    let expires = crate::session::unix_ms(SystemTime::now()) as i64 + days * 86_400_000;
    json!({"id": new_id(), "expiresAt": expires})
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
                Some(2310) => Response::trpc(json!(inventory.cnsa), None),
                _ => Response::trpc_error(400, "inventory needs an explicit ciphersuite"),
            }
        }
        "/api/trpc/mls.retainedKeys" => Response::trpc(json!(retained), None),
        // Every recipient opened this device's sent whisps.
        "/api/trpc/mls.reshares" => Response::trpc(json!({"held": [], "reshare": []}), None),
        "/api/trpc/mls.capabilities" => {
            if inventory.lock().expect("inventory").classical_only_server {
                Response::trpc_error(404, "No procedure found on path")
            } else {
                Response::trpc(json!({"ciphersuites": [1, 79, 2310]}), None)
            }
        }
        "/api/trpc/mls.lastResortKey" => {
            let inventory = inventory.lock().expect("inventory");
            let index = match request.input()["ciphersuite"].as_u64() {
                Some(1) => 0,
                Some(79) => 1,
                Some(2310) => 2,
                _ => return Response::trpc_error(400, "lastResortKey needs a ciphersuite"),
            };
            match &inventory.last_resort {
                None => Response::trpc_error(404, "No procedure found on path"),
                Some(keys) => Response::trpc(keys[index].clone(), None),
            }
        }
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
    let identity = device.restore_identity().expect("identity");
    let signature_key = encode_base64(identity.signature_key().expect("key"));
    let pq_signature_key = encode_base64(
        identity
            .pq_signature_key()
            .expect("pq key")
            .expect("generated pq key"),
    );

    // capabilities, retainedKeys, three inventories and three last-resort keys
    // run concurrently, so compare as a set.
    let mut routes = server.routes();
    routes[1..9].sort();
    assert_eq!(
        routes,
        [
            "POST /api/trpc/mls.register",
            "GET /api/trpc/mls.capabilities",
            "GET /api/trpc/mls.inventory",
            "GET /api/trpc/mls.inventory",
            "GET /api/trpc/mls.inventory",
            "GET /api/trpc/mls.lastResortKey",
            "GET /api/trpc/mls.lastResortKey",
            "GET /api/trpc/mls.lastResortKey",
            "GET /api/trpc/mls.retainedKeys",
            "POST /api/trpc/mls.publish",
            "POST /api/trpc/mls.publish",
            "POST /api/trpc/mls.publish",
        ]
    );
    let requests = server.requests();
    let register = requests
        .iter()
        .find(|r| r.path == "/api/trpc/mls.register")
        .expect("register");
    let mut input = register.input();
    let key = input
        .as_object_mut()
        .expect("registration")
        .remove("receiptKey")
        .expect("History key");
    for (field, size) in [("publicKey", 1216), ("signature", 64)] {
        assert_eq!(
            decode_base64(key[field].as_str().expect("base64").into())
                .expect("key bytes")
                .len(),
            size
        );
    }
    assert!(mls_root.join("history-v1.age").is_file());
    assert_eq!(
        input,
        json!({
            "deviceId": info.device_id,
            "signatureKey": signature_key,
            "pqSignatureKey": pq_signature_key,
            "name": "Test device",
        })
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
            json!({"deviceId": info.device_id, "ciphersuite": 2310}),
        ]
    );

    // Strongest suite first (CNSA -> X-Wing -> Classical): until it lands the
    // device has no KeyPackages and stays out of suite selection.
    let published = publishes(&server);
    assert_eq!(published.len(), 3, "{published:?}");
    for (input, codepoint) in published.iter().zip([0x0906, 0x004F, 0x0001]) {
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
        cnsa: healthy(),
        ..Inventory::default()
    };
    let again = core.prepare_device().await.expect("prepare again");
    assert_eq!(again, info);
    let routes = server.routes();
    assert_eq!(
        routes[12..]
            .iter()
            .filter(|r| r.contains("register") || r.contains("publish"))
            .count(),
        0,
        "{routes:?}"
    );
}

#[tokio::test]
async fn a_failed_post_quantum_publication_never_leaves_the_device_classical_only() {
    // The server records a device's capabilities from what it publishes, so a
    // weaker batch alone would make a new device appear weaker and let a
    // peer preparing meanwhile record a downgrade.
    let server = MockServer::start(|request| match request.path.as_str() {
        "/api/trpc/mls.register" => Response::trpc(json!({"ok": true}), None),
        "/api/trpc/mls.publish" => {
            if request.input()["packages"][0]["ciphersuite"] == json!(2310) {
                Response::trpc_error(500, "cnsa publication failed")
            } else {
                Response::trpc(json!({"ok": true}), None)
            }
        }
        "/api/trpc/mls.inventory" | "/api/trpc/mls.retainedKeys" => Response::trpc(json!([]), None),
        "/api/trpc/mls.capabilities" => {
            Response::trpc(json!({"ciphersuites": [1, 79, 2310]}), None)
        }
        "/api/trpc/mls.lastResortKey" => Response::trpc(Value::Null, None),
        _ => Response::json(404, &Value::Null),
    });
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    sign_in(&store);
    let core = core_at(&server, root.path(), &store);

    assert!(matches!(
        core.prepare_device().await,
        Err(CoreError::Server { status: 500, .. })
    ));
    let published = publishes(&server);
    assert_eq!(published.len(), 1, "{published:?}");
    assert_eq!(published[0]["packages"][0]["ciphersuite"], json!(2310));
}

#[tokio::test]
async fn a_server_without_post_quantum_support_gets_classical_key_packages_only() {
    // The API was rolled back: it would store PQ KeyPackages as classical.
    let inventory = Arc::new(Mutex::new(Inventory {
        last_resort: Some([Value::Null, Value::Null, Value::Null]),
        classical_only_server: true,
        ..Inventory::default()
    }));
    let server = mls_server(Arc::clone(&inventory), Vec::new());
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    sign_in(&store);
    let core = core_at(&server, root.path(), &store);

    core.prepare_device().await.expect("prepare");

    let published = publishes(&server);
    assert_eq!(published.len(), 1, "{published:?}");
    let packages = published[0]["packages"].as_array().expect("packages");
    assert_eq!(packages.len(), 32);
    assert!(packages.iter().all(|p| p["ciphersuite"] == json!(1)));
    assert_eq!(
        packages
            .iter()
            .filter(|p| p["lastResort"] == json!(true))
            .count(),
        1
    );
}

#[tokio::test]
async fn a_device_with_only_classical_keys_tops_up_post_quantum_keys_that_join_pq_groups() {
    // A device published by a pre-PQ build has classical keys but no PQ keys.
    let inventory = Arc::new(Mutex::new(Inventory {
        classical: healthy(),
        post_quantum: Vec::new(),
        cnsa: healthy(),
        last_resort: None,
        ..Inventory::default()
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
async fn each_suite_keeps_a_last_resort_key_that_joins_several_groups_of_that_suite() {
    // The classical and CNSA keys are fresh; the post-quantum one is missing.
    let inventory = Arc::new(Mutex::new(Inventory {
        classical: Vec::new(),
        post_quantum: healthy(),
        cnsa: healthy(),
        last_resort: Some([last_resort_key(30), Value::Null, last_resort_key(30)]),
        ..Inventory::default()
    }));
    let server = mls_server(Arc::clone(&inventory), Vec::new());
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    sign_in(&store);
    let core = core_at(&server, root.path(), &store);
    core.prepare_device().await.expect("prepare");

    let published = publishes(&server);
    assert_eq!(published.len(), 2, "{published:?}");
    // Classical: one-time keys only, topped up to 32.
    let classical = published[1]["packages"].as_array().expect("packages");
    assert_eq!(classical.len(), 32);
    assert!(classical.iter().all(|p| p["ciphersuite"] == json!(1)));
    assert!(classical.iter().all(|p| p.get("lastResort").is_none()));
    // Post-quantum: inventory is healthy, so only the missing last-resort key.
    let post_quantum = published[0]["packages"].as_array().expect("packages");
    assert_eq!(post_quantum.len(), 1);
    let package = &post_quantum[0];
    assert_eq!(package["ciphersuite"], json!(79));
    assert_eq!(package["lastResort"], json!(true));
    assert_eq!(key_package_codepoint(&package["data"]), 0x004F);

    // One saved private state accepts Welcomes into several PQ groups.
    let key = store.values.lock().expect("values")["whisp.core.mls.v1.dXNlci0x"].clone();
    let storage_key = String::from_utf8(key).expect("utf8 key");
    let private = fs::read_to_string(
        account_root(root.path())
            .join("packages")
            .join(format!("{}.age", package["id"].as_str().expect("id"))),
    )
    .expect("private half");
    let data = decode_base64(package["data"].as_str().expect("data").into()).expect("base64");
    for group in ["first", "second"] {
        let creator = MlsClient::new(new_id()).expect("creator");
        creator
            .create_group_with(group.as_bytes().to_vec(), MlsCiphersuite::PostQuantum)
            .expect("create");
        let joiner = MlsClient::restore_state(
            decode_base64(private.clone()).expect("base64"),
            storage_key.clone(),
        )
        .expect("restore");
        joiner
            .join_group(creator.add_member(data.clone()).expect("add").welcome)
            .expect("join");
    }

    // A key expiring within the renewal window is replaced, together with a
    // low inventory in one publish of at most 32 keys.
    *inventory.lock().expect("inventory") = Inventory {
        classical: (0..3).map(|_| new_id()).collect(),
        post_quantum: healthy(),
        cnsa: healthy(),
        last_resort: Some([last_resort_key(2), last_resort_key(30), last_resort_key(30)]),
        ..Inventory::default()
    };
    core.prepare_device().await.expect("prepare again");
    let published = publishes(&server);
    assert_eq!(published.len(), 3, "{published:?}");
    let renewed = published[2]["packages"].as_array().expect("packages");
    assert_eq!(renewed.len(), 32 - 3);
    assert!(renewed.iter().all(|p| p["ciphersuite"] == json!(1)));
    assert_eq!(
        renewed
            .iter()
            .filter(|p| p["lastResort"] == json!(true))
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
            cnsa: healthy(),
            last_resort: None,
            ..Inventory::default()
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

#[tokio::test]
async fn reshare_sent_keys_asks_only_when_holding_keys_and_forgets_unneeded_ones() {
    let inventory = Arc::new(Mutex::new(Inventory::default()));
    let server = mls_server(Arc::clone(&inventory), Vec::new());
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    sign_in(&store);
    let core = core_at(&server, root.path(), &store);
    core.prepare_device().await.expect("prepare");
    let before = server.routes().len();
    assert_eq!(core.reshare_sent_keys().await.expect("nothing held"), 0);
    assert_eq!(server.routes().len(), before);

    let key = store.values.lock().expect("values")["whisp.core.mls.v1.dXNlci0x"].clone();
    let held = account_root(root.path()).join("held");
    std::fs::create_dir_all(&held).expect("held directory");
    let opened = held.join(format!("{}.age", new_id()));
    let sealed = whisp_mls::seal_local("{}".into(), String::from_utf8(key).expect("utf8 key"))
        .expect("seal");
    std::fs::write(&opened, encode_base64(sealed)).expect("held key");
    assert_eq!(core.reshare_sent_keys().await.expect("reshare"), 0);
    assert_eq!(server.routes()[before..], ["GET /api/trpc/mls.reshares"]);
    assert!(!opened.exists());
}

/// First-run provisioning generates up to 64 KeyPackages. Each private file
/// must still hold the identity plus exactly its own KeyPackage, restorable
/// with the storage key. Prints the former per-package path (decrypt identity
/// and flush the directory for every key) next to the batch for comparison.
#[test]
fn provisioning_decrypts_the_identity_once_and_keeps_one_key_per_private_file() {
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    let paths = AccountPaths::new(root.path(), "user-1");
    fs::create_dir_all(paths.root.join("packages")).expect("packages dir");
    let device =
        open_locked(&paths, &store, "user-1", DeviceAccess::CreateIfMissing).expect("device");
    let suites = [
        SuiteInventory {
            suite: MlsCiphersuite::PostQuantum,
            available: 0,
            renew_last_resort: true,
        },
        SuiteInventory {
            suite: MlsCiphersuite::Classical,
            available: 0,
            renew_last_resort: true,
        },
    ];
    let total: usize = suites
        .iter()
        .map(|s| s.one_time_wanted() + usize::from(s.renew_last_resort))
        .sum();

    let legacy = std::time::Instant::now();
    for inventory in &suites {
        for _ in 0..inventory.one_time_wanted() + usize::from(inventory.renew_last_resort) {
            let participant = device.restore_identity().expect("restore");
            participant
                .key_package_for(inventory.suite)
                .expect("key package");
            write_private_file(
                paths
                    .root
                    .join("packages")
                    .join(format!("legacy-{}.age", new_id()))
                    .to_string_lossy()
                    .into_owned(),
                encode_base64(
                    participant
                        .export_state(device.storage_key.clone())
                        .expect("export"),
                ),
            )
            .expect("write");
        }
    }
    let legacy_ms = legacy.elapsed().as_secs_f64() * 1000.0;

    let batched = std::time::Instant::now();
    let batches =
        maintain_packages(&device, &HashSet::new(), &suites, SystemTime::now()).expect("maintain");
    let batched_ms = batched.elapsed().as_secs_f64() * 1000.0;
    println!("BENCH_CORE|provision_{total}_key_packages_per_package_ms|{legacy_ms:.1}");
    println!("BENCH_CORE|provision_{total}_key_packages_batched_ms|{batched_ms:.1}");

    let uploads: Vec<&PackageUpload> = batches.iter().flatten().collect();
    assert_eq!(uploads.len(), total);
    let identity_entries = MlsClient::restore_state(
        decode_base64(fs::read_to_string(paths.root.join("identity.age")).expect("identity"))
            .expect("base64"),
        device.storage_key.clone(),
    )
    .expect("identity")
    .export_state(device.storage_key.clone())
    .map(|sealed| sealed.len())
    .expect("export");
    for upload in uploads {
        let path = paths
            .root
            .join("packages")
            .join(format!("{}.age", upload.id));
        let restored = MlsClient::restore_state(
            decode_base64(fs::read_to_string(&path).expect("private file")).expect("base64"),
            device.storage_key.clone(),
        )
        .expect("each private file restores with the storage key");
        // A file grows by one KeyPackage's private keys, never by every
        // earlier package of the batch.
        let size = restored
            .export_state(device.storage_key.clone())
            .expect("export")
            .len();
        assert!(
            size < identity_entries + 64 * 1024,
            "private file {} holds {size} bytes",
            upload.id
        );
    }
}

#[tokio::test]
async fn history_and_friends_verify_the_same_copy_and_only_forward_authentic_markers() {
    use whisp_mls::history::{self, Envelope, Reader, Receipt, Target};
    let root = tempfile::tempdir().unwrap();
    let peer = tempfile::tempdir().unwrap();
    let tablet = tempfile::tempdir().unwrap();
    let peer_root = peer.path().to_str().unwrap();
    let tablet_root = tablet.path().to_str().unwrap();
    let peer_id = new_id();
    let peer_identity = MlsClient::new(peer_id.clone()).unwrap();
    let tablet_id = new_id();
    let tablet_key = generate_storage_key();
    let tablet_identity = MlsClient::new(tablet_id.clone()).unwrap();
    let tablet_target = json!({
        "deviceId":tablet_id, "userId":"user-1",
        "signatureKey":encode_base64(tablet_identity.signature_key().unwrap()),
        "receiptKey":history::register(tablet_root,&tablet_key,"user-1",&tablet_id,&tablet_identity).unwrap(),
    });
    let delivery = new_id();
    let receipt = Receipt {
        delivery: &delivery,
        sender: "bea",
        recipient: "user-1",
    };
    let signed = receipt.sign(&peer_identity, &peer_id, true).unwrap();
    let signature = encode_base64(peer_identity.signature_key().unwrap());
    let source = Arc::new(Mutex::new(Value::Null));
    let registered = Arc::clone(&source);
    let id = delivery.clone();
    let server = MockServer::start(move |request| {
        let mut source = registered.lock().unwrap();
        match request.path.as_str() {
            "/api/trpc/mls.register" => {
                let mut target = request.input();
                target["userId"] = json!("user-1");
                *source = target;
                Response::trpc(json!({"ok":true}), None)
            }
            "/api/trpc/friends.history" => {
                assert_eq!(request.input()["deviceId"], source["deviceId"]);
                if source["compact"] == true {
                    assert_eq!(request.input()["referencesOnly"], true);
                    return Response::trpc(
                        json!({"sent":0,"received":1,"entries":[{
                            "id":id,"sentByMe":false,"sentAt":42000,"openedAt":45000,"hasMarker":true,
                        }]}),
                        None,
                    );
                }
                let mut swapped = source["row"].clone();
                swapped["id"] = json!(new_id());
                Response::trpc(
                    json!({"sent":0,"received":2,"entries":[source["row"],swapped]}),
                    None,
                )
            }
            "/api/trpc/friends.receiptMarkers" => {
                assert_eq!(request.input()["deliveries"], json!([id]));
                Response::trpc(json!([source["row"]]), None)
            }
            "/api/trpc/friends.list" if source["compact"] == true => {
                assert_eq!(request.input()["referencesOnly"], true);
                Response::trpc(
                    json!([{"id":"bea","name":"Bea","partnerLastActivityTimestamp":42000,
                    "lastReceipt":{"id":id,"sentByMe":false}}]),
                    None,
                )
            }
            "/api/trpc/friends.list" => Response::trpc(
                json!([{
                    "id":"bea","name":"Bea","partnerLastActivityTimestamp":42000,"lastReceipt":source["row"],
                }]),
                None,
            ),
            "/api/trpc/messages.inbox" => Response::trpc(json!([]), None),
            "/api/trpc/mls.pendingReceipts" => {
                let item = json!({"deliveryId":id,"sender":"bea","recipient":"user-1","target":tablet_target,"envelope":source["row"]["envelope"]});
                let mut wrong = item.clone();
                wrong["deliveryId"] = json!(new_id());
                Response::trpc(json!([wrong, item]), None)
            }
            "/api/trpc/mls.shareReceipts" => Response::trpc(json!({"ok":true}), None),
            _ => Response::json(404, &Value::Null),
        }
    });
    let store = MemoryStore::default();
    sign_in(&store);
    let core = core_at(&server, root.path(), &store);
    let session = core.active_session().await.unwrap();
    let device = core
        .device(&session, DeviceAccess::CreateIfMissing)
        .await
        .unwrap();
    core.register_device(&session, &device).await.unwrap();
    {
        let mut source = source.lock().unwrap();
        let target: Target = serde_json::from_value(source.clone()).unwrap();
        source["row"] = json!({"id":delivery,"sentByMe":false,"sentAt":42000,"openedAt":45000,"envelope":{
            "senderDeviceId":peer_id,"signatureKey":signature,"ciphertext":signed.seal(peer_root,&target).unwrap()
        }});
    }
    let page = core
        .friend_history("bea".into(), crate::HistoryFilter::All, None)
        .await
        .unwrap();
    assert_eq!(page.entries[0].media_kind, Some(crate::MediaKind::Video));
    assert_eq!(page.entries[1].media_kind, None);
    assert!(matches!(
        core.friends().await.unwrap()[0].activity,
        Some(crate::FriendActivity::Received {
            media_kind: Some(crate::MediaKind::Video),
            unread: false,
            ..
        })
    ));
    let visible = core.friends.latest().unwrap();
    core.refresh_inbox_impl().await.unwrap();
    assert_eq!(visible, core.friends.latest().unwrap());
    source.lock().unwrap()["compact"] = json!(true);
    core.history_cache.lock().unwrap().forget("bea");
    let metadata = core
        .friend_history("bea".into(), crate::HistoryFilter::All, None)
        .await
        .unwrap();
    assert!(metadata.entries[0].marker_pending);
    assert_eq!(metadata.entries[0].media_kind, None);
    let resolved = core.history_media("bea".into(), metadata).await.unwrap();
    assert_eq!(
        resolved.entries[0].media_kind,
        Some(crate::MediaKind::Video)
    );
    assert!(!resolved.entries[0].marker_pending);
    for _ in 0..3 {
        core.refresh_inbox_impl().await.unwrap();
        assert_eq!(visible, core.friends.latest().unwrap());
    }
    assert_eq!(
        server
            .requests()
            .iter()
            .filter(|r| r.path.ends_with("receiptMarkers"))
            .count(),
        1
    );
    source.lock().unwrap()["compact"] = json!(false);
    core.sync_receipt_copies(&session, &device).await.unwrap();
    let requests = server.requests();
    let shared = requests
        .iter()
        .find(|r| r.path.ends_with("mls.shareReceipts"))
        .unwrap()
        .input();
    let copies = shared["copies"].as_array().unwrap();
    assert_eq!(copies.len(), 1);
    assert_eq!(copies[0]["deviceId"], tablet_id);
    let forwarded = Envelope {
        sender_device_id: peer_id,
        signature_key: signature,
        ciphertext: copies[0]["ciphertext"].as_str().unwrap().into(),
    };
    assert!(
        Reader::load(tablet_root, &tablet_key)
            .unwrap()
            .open(tablet_root, &tablet_id, &receipt, &forwarded)
            .unwrap()
            .video()
    );
    std::fs::remove_file(device.root.join("history-v1.age")).unwrap();
    core.refresh_inbox_impl().await.unwrap();
    let page = core
        .friend_history("bea".into(), crate::HistoryFilter::All, None)
        .await
        .unwrap();
    assert_eq!(page.entries[0].media_kind, None);
    assert!(page.entries[0].opened_at.is_some());
}

#[tokio::test]
async fn prepare_device_refreshes_session_cookie_after_thirty_days() {
    let inventory = Arc::new(Mutex::new(Inventory {
        classical: healthy(),
        post_quantum: healthy(),
        cnsa: healthy(),
        last_resort: Some([
            last_resort_key(30),
            last_resort_key(30),
            last_resort_key(30),
        ]),
        ..Inventory::default()
    }));
    let server = MockServer::start(move |request| {
        if request.path == "/api/auth/get-session" {
            return Response::json(
                200,
                &json!({
                    "session": { "id": "sess-1" },
                    "user": { "id": "user-1", "name": "augie", "discordUsername": "augie" }
                }),
            )
            .with_header(
                "Set-Cookie",
                "better-auth.session_token=token.signature; Max-Age=34560000; Path=/; HttpOnly",
            );
        }
        let inv = inventory.lock().expect("inventory");
        match request.path.as_str() {
            "/api/trpc/mls.register" | "/api/trpc/mls.publish" => {
                Response::trpc(json!({ "ok": true }), None)
            }
            "/api/trpc/mls.capabilities" => {
                Response::trpc(json!({ "ciphersuites": [1, 79, 2310] }), None)
            }
            "/api/trpc/mls.retainedKeys" => Response::trpc(json!([]), None),
            "/api/trpc/mls.reshares" => Response::trpc(json!({ "held": [], "reshare": [] }), None),
            "/api/trpc/mls.inventory" => Response::trpc(json!(inv.classical), None),
            "/api/trpc/mls.lastResortKey" => {
                Response::trpc(inv.last_resort.as_ref().unwrap()[0].clone(), None)
            }
            _ => Response::json(404, &Value::Null),
        }
    });
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    // Seed a session with only 100 days remaining (< 370 day refresh threshold).
    let now_ms = crate::session::unix_ms(SystemTime::now());
    let aging_expiry = now_ms + 100 * 86_400_000;
    crate::session::write_stored(
        &store,
        &crate::session::tests::session("better-auth.session_token", Some(aging_expiry)),
    )
    .expect("seed aging session");

    let core = core_at(&server, root.path(), &store);
    core.prepare_device().await.expect("prepare");

    assert!(
        server
            .requests()
            .iter()
            .any(|r| r.path == "/api/auth/get-session"),
        "expected prepare_device to refresh an aging session via get-session"
    );
    let refreshed = crate::session::read_stored(&store)
        .expect("read refreshed session")
        .expect("session exists");
    let new_expiry = refreshed.cookies["better-auth.session_token"]
        .expires_at_ms
        .expect("new expiry");
    assert!(new_expiry > now_ms + 390 * 86_400_000);
}
