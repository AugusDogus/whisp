//! Fixtures are written exactly as the Expo app writes them (its
//! `apps/expo/src/utils/mls-device.ts` and `mls-native-config.ts`, removed from
//! the tree and kept in git history, and `@better-auth/expo` 1.6
//! `getSetCookie` / `storageAdapter`), with the same `whisp_mls` functions its
//! native module called.
use super::*;
use crate::{
    MediaKind, OutboxStatus, SessionState,
    config::tests::config as core_config,
    secure_store::{keys, tests::MemoryStore},
    session::tests::account,
};
use serde_json::json;
use whisp_mls::{generate_storage_key, new_id, write_private_file};

const USER: &str = "user-1";
const LAUNCH_A: &str = "launch-a";
const LAUNCH_B: &str = "launch-b";

struct Fixture {
    _dir: tempfile::TempDir,
    root: PathBuf,
    config: ValidatedConfig,
    store: MemoryStore,
    install: LegacyInstall,
    legacy_items: Vec<LegacySecureItem>,
}

/// A legacy account: its Expo directory, storage key, device, and queued job.
struct ExpoAccount {
    name: String,
    dir: PathBuf,
    key: String,
    device_id: String,
    job_id: Option<String>,
}

fn now() -> SystemTime {
    SystemTime::now()
}

fn iso(offset_days: i64) -> String {
    let ms = crate::session::unix_ms(now()) as i64 + offset_days * 86_400_000;
    let secs = ms.div_euclid(1000);
    let days = secs.div_euclid(86_400);
    let rem = secs.rem_euclid(86_400);
    let (year, month, day) = civil_from_days(days);
    format!(
        "{year:04}-{month:02}-{day:02}T{:02}:{:02}:{:02}.000Z",
        rem / 3600,
        (rem % 3600) / 60,
        rem % 60
    )
}

/// Howard Hinnant's `civil_from_days`, for `Date.toISOString()` fixtures.
fn civil_from_days(days: i64) -> (i64, u32, u32) {
    let z = days + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z - era * 146_097;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let y = yoe + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = (doy - (153 * mp + 2) / 5 + 1) as u32;
    let m = if mp < 10 { mp + 3 } else { mp - 9 } as u32;
    (if m <= 2 { y + 1 } else { y }, m, d)
}

impl Fixture {
    fn new() -> Self {
        let dir = tempfile::tempdir().expect("temp dir");
        let root = dir.path().to_path_buf();
        let config = ValidatedConfig::validate(&core_config(&root)).expect("config");
        let documents = root.join("expo/Documents");
        let caches = root.join("expo/Library/Caches");
        let receipts = root.join("expo/Library/Application Support/whisp-send-receipts");
        for directory in [&documents, &caches] {
            fs::create_dir_all(directory).expect("expo directories");
        }
        Self {
            _dir: dir,
            install: LegacyInstall {
                document_dir: documents.to_string_lossy().into_owned(),
                cache_dir: caches.to_string_lossy().into_owned(),
                send_receipt_dir: Some(receipts.to_string_lossy().into_owned()),
                secure_items: LegacySecureItems::Read {
                    items: Vec::new(),
                    unreadable_keys: Vec::new(),
                },
            },
            root,
            config,
            store: MemoryStore::default(),
            legacy_items: Vec::new(),
        }
    }

    fn documents(&self) -> PathBuf {
        PathBuf::from(&self.install.document_dir)
    }

    fn set_item(&mut self, key: &str, value: &str) {
        self.legacy_items.retain(|item| item.key != key);
        self.legacy_items.push(LegacySecureItem {
            key: key.into(),
            value: value.into(),
        });
        self.install.secure_items = LegacySecureItems::Read {
            items: self.legacy_items.clone(),
            unreadable_keys: Vec::new(),
        };
    }

    /// `SecureStore.setItem` through `storageAdapter`: values above 1800
    /// characters go to `<key>.0..N`, and the base key holds the marker.
    fn set_better_auth_item(&mut self, key: &str, value: &str) {
        if value.len() <= 1800 {
            self.set_item(key, value);
            return;
        }
        let chunks: Vec<String> = value
            .as_bytes()
            .chunks(1800)
            .map(|c| String::from_utf8(c.to_vec()).expect("ascii fixture"))
            .collect();
        for (index, chunk) in chunks.iter().enumerate() {
            self.set_item(&format!("{key}.{index}"), chunk);
        }
        self.set_item(key, &format!("\u{1}ba-chunks:{}", chunks.len()));
    }

    /// A signed-in Expo client: `getSetCookie` jar plus the cached session.
    fn sign_in_expo(&mut self, extra_cookies: usize) {
        let mut jar = serde_json::Map::new();
        jar.insert(
            "better-auth.session_token".into(),
            json!({"value": "token.signature", "expires": iso(7)}),
        );
        for index in 0..extra_cookies {
            jar.insert(
                format!("better-auth.extra_{index}"),
                json!({"value": "x".repeat(200), "expires": null}),
            );
        }
        self.set_better_auth_item(COOKIE_KEY, &serde_json::Value::Object(jar).to_string());
        self.set_better_auth_item(
            SESSION_DATA_KEY,
            &json!({
                "session": {"id": "s1", "userId": USER, "token": "token", "expiresAt": iso(7)},
                "user": {"id": USER, "name": "augie", "email": "a@example.com", "image": null,
                         "discordUsername": "augie", "emailVerified": true},
            })
            .to_string(),
        );
    }

    /// `loadDevice` + `replenishKeys` + a native `enqueue`, as the Expo app runs them.
    fn expo_account(&mut self, user_id: &str, queue_send: bool) -> ExpoAccount {
        let name = account_name(user_id);
        let dir = self.documents().join("mls-v1").join(&name);
        for sub in ["packages", "conversations"] {
            fs::create_dir_all(dir.join(sub)).expect("expo account dirs");
        }
        let key = generate_storage_key();
        self.set_item(&format!("whisp.mls.v1.{name}"), &key);
        let device_id = new_id();
        let client = MlsClient::new(device_id.clone()).expect("client");
        write_private_file(
            dir.join("identity.age").to_string_lossy().into_owned(),
            encode_base64(client.export_state(key.clone()).expect("export")),
        )
        .expect("identity");
        write_private_file(
            dir.join("device.json").to_string_lossy().into_owned(),
            json!({"deviceId": device_id}).to_string(),
        )
        .expect("manifest");
        // A private KeyPackage, persisted before publishing.
        let participant = MlsClient::restore_state(
            decode_base64(fs::read_to_string(dir.join("identity.age")).expect("read"))
                .expect("b64"),
            key.clone(),
        )
        .expect("restore");
        participant.key_package().expect("key package");
        write_private_file(
            dir.join("packages")
                .join(format!("{}.age", new_id()))
                .to_string_lossy()
                .into_owned(),
            encode_base64(participant.export_state(key.clone()).expect("export")),
        )
        .expect("package");
        let job_id = queue_send.then(|| {
            let source = self.root.join("capture.jpg");
            fs::write(&source, b"jpeg bytes").expect("capture");
            let config = json!({
                "root": dir.to_string_lossy(),
                "userId": user_id,
                "deviceId": device_id,
                "storageKey": key,
                "cookie": "better-auth.session_token=token.signature",
                "baseUrl": "http://127.0.0.1:9",
                "uploadthingVersion": "7.7.4",
                "allowInsecureHttp": true,
            })
            .to_string();
            let id = new_id();
            whisp_mls::enqueue_send_job(
                config,
                json!({"id": id, "deviceId": device_id, "source": source.to_string_lossy(),
                       "kind": "photo", "recipients": ["friend-1"], "groupId": null})
                .to_string(),
            )
            .expect("enqueue")
        });
        ExpoAccount {
            name,
            dir,
            key,
            device_id,
            job_id,
        }
    }

    fn run(&self, launch: &str) -> LegacyImportOutcome {
        run(&self.config, &self.store, &self.install, launch, now()).expect("run")
    }

    fn native_root(&self, user_id: &str) -> PathBuf {
        AccountPaths::new(&self.config.app_data_dir, user_id).root
    }

    fn native_key(&self, user_id: &str) -> Option<String> {
        let name = AccountPaths::new(&self.config.app_data_dir, user_id).storage_key_name;
        self.store
            .values
            .lock()
            .expect("values")
            .get(&name)
            .map(|v| String::from_utf8(v.clone()).expect("utf8"))
    }

    fn core(&self) -> Arc<WhispCore> {
        WhispCore::new(core_config(&self.root), Box::new(self.store.clone())).expect("core")
    }
}

fn imported(outcome: LegacyImportOutcome) -> LegacyImportReport {
    match outcome {
        LegacyImportOutcome::Imported { report } => report,
        other => panic!("expected Imported, got {other:?}"),
    }
}

fn account_result(report: &LegacyImportReport, user_id: &str) -> LegacyAccountResult {
    report
        .accounts
        .iter()
        .find(|a| a.user_id == user_id)
        .map(|a| a.result.clone())
        .expect("account in report")
}

#[tokio::test]
async fn imports_identity_session_and_queued_send_that_the_core_then_uses() {
    let mut fixture = Fixture::new();
    fixture.sign_in_expo(0);
    let expo = fixture.expo_account(USER, true);

    let report = imported(fixture.run(LAUNCH_A));

    assert_eq!(
        account_result(&report, USER),
        LegacyAccountResult::Imported {
            device_id: expo.device_id.clone(),
            queued_sends: 1
        }
    );
    assert_eq!(
        report.session,
        LegacySessionImport::Imported { account: account() }
    );
    // The native layout holds the same identity under the same key.
    let root = fixture.native_root(USER);
    assert_eq!(fixture.native_key(USER).as_deref(), Some(expo.key.as_str()));
    assert_eq!(
        manifest_device_id(&root).expect("manifest"),
        Some(expo.device_id.clone())
    );
    open_identity(&root, &expo.key).expect("identity opens from the native copy");
    assert_eq!(
        fs::read_dir(root.join("packages"))
            .expect("packages")
            .count(),
        1
    );
    assert!(!root.parent().expect("parent").join(STAGING_DIR).exists());
    // Lease lock files are not state and were not copied.
    let job_id = expo.job_id.expect("job");
    assert!(root.join("sends").join(&job_id).join("job.age").is_file());
    assert!(!root.join("sends").join(format!("{job_id}.lock")).exists());
    // The legacy copy is untouched on the import launch.
    assert!(expo.dir.join("identity.age").is_file());

    // The core restores the imported session and resumes the queued whisp.
    let core = fixture.core();
    assert_eq!(
        core.restore_session().await.expect("restore"),
        SessionState::SignedIn { account: account() }
    );
    let outbox = core.outbox().await.expect("outbox");
    assert_eq!(outbox.len(), 1);
    assert_eq!(outbox[0].job_id, job_id);
    assert_eq!(outbox[0].media_kind, MediaKind::Photo);
    assert!(matches!(outbox[0].status, OutboxStatus::Sending { .. }));
}

#[test]
fn verification_defers_cleanup_until_the_legacy_keychain_unlocks() {
    let mut fixture = Fixture::new();
    fixture.sign_in_expo(0);
    let expo = fixture.expo_account(USER, false);
    imported(fixture.run(LAUNCH_A));
    let items = std::mem::replace(&mut fixture.install.secure_items, LegacySecureItems::Locked);
    assert_eq!(fixture.run(LAUNCH_B), LegacyImportOutcome::Locked);
    assert!(expo.dir.exists());
    fixture.install.secure_items = items;
    assert!(matches!(
        fixture.run(LAUNCH_B),
        LegacyImportOutcome::Verified { .. }
    ));
    assert!(!expo.dir.exists());
}

#[test]
fn a_later_launch_verifies_then_retires_the_expo_copy() {
    let mut fixture = Fixture::new();
    fixture.sign_in_expo(0);
    let expo = fixture.expo_account(USER, false);
    let encrypted = fixture.documents().join("whisp-encrypted");
    fs::create_dir_all(&encrypted).expect("uploads dir");
    let profiles = PathBuf::from(&fixture.install.cache_dir).join("profiles-v1.json");
    fs::write(&profiles, "{}").expect("profile cache");

    let report = imported(fixture.run(LAUNCH_A));
    // A second call in the same launch never deletes anything.
    assert_eq!(
        fixture.run(LAUNCH_A),
        LegacyImportOutcome::Imported {
            report: report.clone()
        }
    );
    assert!(expo.dir.exists());
    let importer_status = |fixture: &Fixture| match read_marker(&fixture.config).expect("marker") {
        None | Some(Marker::Pending { .. }) => "pending",
        Some(Marker::Imported { .. }) => "imported",
        Some(Marker::Finished { .. }) => "finished",
    };
    assert_eq!(importer_status(&fixture), "imported");

    assert_eq!(
        fixture.run(LAUNCH_B),
        LegacyImportOutcome::Verified {
            report: report.clone(),
            retain_secure_keys: Vec::new()
        }
    );
    assert!(!fixture.documents().join("mls-v1").exists());
    assert!(!encrypted.exists());
    assert!(!profiles.exists());
    // Interrupted before native finished deleting secrets: verifying again is safe.
    assert!(matches!(
        fixture.run("launch-c"),
        LegacyImportOutcome::Verified { .. }
    ));

    finish(&fixture.config).expect("finish");
    finish(&fixture.config).expect("finish is idempotent");
    assert_eq!(importer_status(&fixture), "finished");
    assert_eq!(
        fixture.run("launch-d"),
        LegacyImportOutcome::Finished {
            report: Some(report)
        }
    );
    // The native copy keeps working.
    open_identity(&fixture.native_root(USER), &expo.key).expect("identity");
}

#[test]
fn rerunning_after_a_crash_before_the_marker_is_idempotent() {
    let mut fixture = Fixture::new();
    fixture.sign_in_expo(0);
    let expo = fixture.expo_account(USER, true);
    let first = imported(fixture.run(LAUNCH_A));
    // Crash after every write but before the marker became durable.
    fs::remove_file(fixture.config.app_data_dir.join(MARKER_FILE)).expect("drop marker");
    let identity = fs::read(fixture.native_root(USER).join("identity.age")).expect("identity");

    let second = imported(fixture.run(LAUNCH_B));

    assert_eq!(account_result(&second, USER), account_result(&first, USER));
    // The native session written by the first run is the same session.
    assert_eq!(second.session, LegacySessionImport::KeptNative);
    assert_eq!(
        fs::read(fixture.native_root(USER).join("identity.age")).expect("identity"),
        identity
    );
    assert_eq!(fixture.native_key(USER).as_deref(), Some(expo.key.as_str()));
}

#[test]
fn a_crash_mid_copy_or_before_the_rename_is_completed_on_the_next_run() {
    let mut fixture = Fixture::new();
    let expo = fixture.expo_account(USER, true);
    let root = fixture.native_root(USER);
    let account_dir = root.parent().expect("parent").to_path_buf();

    // Crash during the copy: a partial staging directory, no key, no root.
    fs::create_dir_all(account_dir.join(STAGING_DIR).join("sends")).expect("staging");
    fs::write(account_dir.join(STAGING_DIR).join("identity.age"), "trunc").expect("partial");
    // A native root without identity (empty key directories) is replaceable.
    fs::create_dir_all(root.join("packages")).expect("empty native root");

    let report = imported(fixture.run(LAUNCH_A));
    assert!(matches!(
        account_result(&report, USER),
        LegacyAccountResult::Imported {
            queued_sends: 1,
            ..
        }
    ));
    open_identity(&root, &expo.key).expect("identity");
    assert!(!account_dir.join(STAGING_DIR).exists());

    // Crash after the key write, before the rename: staging is complete.
    let mut fixture = Fixture::new();
    let expo = fixture.expo_account(USER, false);
    let root = fixture.native_root(USER);
    let account_dir = root.parent().expect("parent").to_path_buf();
    copy_tree(&expo.dir, &account_dir.join(STAGING_DIR)).expect("staging copy");
    fixture.store.values.lock().expect("values").insert(
        AccountPaths::new(&fixture.config.app_data_dir, USER).storage_key_name,
        expo.key.clone().into_bytes(),
    );
    let report = imported(fixture.run(LAUNCH_A));
    assert_eq!(
        account_result(&report, USER),
        LegacyAccountResult::Imported {
            device_id: expo.device_id,
            queued_sends: 0
        }
    );
    open_identity(&root, &expo.key).expect("identity");
}

#[test]
fn a_wrong_key_imports_nothing_for_that_account_and_keeps_its_expo_state() {
    let mut fixture = Fixture::new();
    fixture.sign_in_expo(0);
    let expo = fixture.expo_account(USER, true);
    fixture.set_item(
        &format!("whisp.mls.v1.{}", expo.name),
        &generate_storage_key(),
    );

    let report = imported(fixture.run(LAUNCH_A));

    assert_eq!(
        account_result(&report, USER),
        LegacyAccountResult::Failed {
            reason: LegacyAccountFailure::WrongKey
        }
    );
    assert!(!fixture.native_root(USER).exists());
    assert_eq!(fixture.native_key(USER), None);
    // Signing in still works: the session was imported.
    assert!(matches!(
        report.session,
        LegacySessionImport::Imported { .. }
    ));
    // Retirement keeps the account's Expo directory and key.
    let LegacyImportOutcome::Verified {
        retain_secure_keys, ..
    } = fixture.run(LAUNCH_B)
    else {
        panic!("expected Verified")
    };
    assert_eq!(retain_secure_keys, [format!("whisp.mls.v1.{}", expo.name)]);
    assert!(expo.dir.join("identity.age").is_file());
}

#[test]
fn partial_legacy_states_import_what_exists() {
    // Signed in, never opened encryption: only the session.
    let mut fixture = Fixture::new();
    fixture.sign_in_expo(0);
    let report = imported(fixture.run(LAUNCH_A));
    assert!(report.accounts.is_empty());
    assert!(matches!(
        report.session,
        LegacySessionImport::Imported { .. }
    ));

    // Identity without its key (Expo showed "encryption key is missing"),
    // a directory Expo created before writing an identity, and a signed-out jar.
    let mut fixture = Fixture::new();
    let expo = fixture.expo_account(USER, false);
    fixture.legacy_items.clear();
    fixture.set_item(COOKIE_KEY, "{}");
    let empty = fixture
        .documents()
        .join("mls-v1")
        .join(account_name("user-2"));
    fs::create_dir_all(empty.join("packages")).expect("empty account");
    let report = imported(fixture.run(LAUNCH_A));
    assert_eq!(
        report.accounts,
        [LegacyAccountImport {
            user_id: USER.into(),
            result: LegacyAccountResult::Failed {
                reason: LegacyAccountFailure::MissingKey
            }
        }]
    );
    assert_eq!(report.session, LegacySessionImport::SignedOut);
    assert!(expo.dir.exists());

    // Two accounts (Expo keeps state across sign-outs): both are imported.
    let mut fixture = Fixture::new();
    fixture.sign_in_expo(0);
    fixture.expo_account(USER, false);
    fixture.expo_account("user-2", true);
    let report = imported(fixture.run(LAUNCH_A));
    assert!(matches!(
        account_result(&report, "user-2"),
        LegacyAccountResult::Imported {
            queued_sends: 1,
            ..
        }
    ));
    assert!(matches!(
        account_result(&report, USER),
        LegacyAccountResult::Imported {
            queued_sends: 0,
            ..
        }
    ));
}

#[test]
fn chunked_cookie_jars_are_reassembled_and_torn_ones_fail_closed() {
    let mut fixture = Fixture::new();
    fixture.sign_in_expo(12);
    assert!(
        fixture
            .legacy_items
            .iter()
            .any(|i| i.key == format!("{COOKIE_KEY}.1")),
        "fixture must be chunked"
    );
    let report = imported(fixture.run(LAUNCH_A));
    assert!(matches!(
        report.session,
        LegacySessionImport::Imported { .. }
    ));
    let stored = crate::session::read_stored(&fixture.store)
        .expect("read")
        .expect("stored");
    assert_eq!(stored.cookies.len(), 13);
    assert_eq!(
        stored.cookies["better-auth.session_token"].value,
        "token.signature"
    );

    let mut fixture = Fixture::new();
    fixture.sign_in_expo(12);
    fixture
        .legacy_items
        .retain(|i| i.key != format!("{COOKIE_KEY}.1"));
    fixture.set_item("unrelated", "x");
    let report = imported(fixture.run(LAUNCH_A));
    assert_eq!(report.session, LegacySessionImport::Unreadable);
    assert_eq!(
        crate::session::read_stored(&fixture.store).expect("read"),
        None
    );
}

#[test]
fn expired_unreadable_and_native_sessions_are_not_imported() {
    let mut fixture = Fixture::new();
    fixture.sign_in_expo(0);
    fixture.set_item(
        COOKIE_KEY,
        &json!({"better-auth.session_token": {"value": "t.s", "expires": iso(-1)}}).to_string(),
    );
    assert_eq!(
        imported(fixture.run(LAUNCH_A)).session,
        LegacySessionImport::Expired
    );

    let mut fixture = Fixture::new();
    fixture.sign_in_expo(0);
    fixture.legacy_items.retain(|i| i.key != SESSION_DATA_KEY);
    fixture.set_item("unrelated", "x");
    assert_eq!(
        imported(fixture.run(LAUNCH_A)).session,
        LegacySessionImport::Unreadable
    );

    let mut fixture = Fixture::new();
    fixture.sign_in_expo(0);
    crate::test_server::sign_in(&fixture.store);
    let before = fixture.store.values.lock().expect("values")[keys::SESSION].clone();
    assert_eq!(
        imported(fixture.run(LAUNCH_A)).session,
        LegacySessionImport::KeptNative
    );
    assert_eq!(
        fixture.store.values.lock().expect("values")[keys::SESSION],
        before
    );
}

#[test]
fn an_install_without_expo_data_finishes_and_a_locked_keychain_defers() {
    let mut fixture = Fixture::new();
    fixture.install.secure_items = LegacySecureItems::Locked;
    fixture.expo_account(USER, false);
    fixture.install.secure_items = LegacySecureItems::Locked;
    assert_eq!(fixture.run(LAUNCH_A), LegacyImportOutcome::Locked);
    assert!(matches!(
        read_marker(&fixture.config).expect("marker"),
        Some(Marker::Pending { .. })
    ));
    assert!(!fixture.native_root(USER).exists());

    let fixture = Fixture::new();
    assert_eq!(fixture.run(LAUNCH_A), LegacyImportOutcome::NothingToImport);
    assert_eq!(
        fixture.run(LAUNCH_B),
        LegacyImportOutcome::Finished { report: None }
    );
}

#[test]
fn a_different_native_device_is_kept_and_the_expo_one_retained() {
    let mut fixture = Fixture::new();
    let expo = fixture.expo_account(USER, false);
    let root = fixture.native_root(USER);
    fs::create_dir_all(&root).expect("native root");
    let native_device = new_id();
    fs::write(
        root.join("device.json"),
        json!({"deviceId": native_device}).to_string(),
    )
    .expect("native manifest");

    let report = imported(fixture.run(LAUNCH_A));

    assert_eq!(
        account_result(&report, USER),
        LegacyAccountResult::KeptNativeDevice {
            device_id: Some(native_device)
        }
    );
    assert_eq!(fixture.native_key(USER), None);
    assert!(expo.dir.exists());
}

#[test]
fn expo_transfer_receipts_become_native_receipts() {
    let mut fixture = Fixture::new();
    let expo = fixture.expo_account(USER, true);
    let job = expo.job_id.clone().expect("job");
    let receipts = PathBuf::from(fixture.install.send_receipt_dir.clone().expect("dir"));
    fs::create_dir_all(&receipts).expect("receipts dir");
    // `WhispSendManager.urlSession(_:task:didCompleteWithError:)`.
    fs::write(
        receipts.join(format!("{}:{job}", expo.device_id)),
        json!({"deviceId": expo.device_id, "id": job, "success": true}).to_string(),
    )
    .expect("receipt");
    // Another device's receipt is ignored.
    let other = new_id();
    fs::write(
        receipts.join(format!("{other}:{job}")),
        json!({"deviceId": other, "id": job, "success": true}).to_string(),
    )
    .expect("foreign receipt");

    imported(fixture.run(LAUNCH_A));

    let receipts_dir = fixture.config.transfer_receipt_dir();
    let names: Vec<String> = fs::read_dir(&receipts_dir)
        .expect("native receipts")
        .map(|e| e.expect("entry").file_name().to_string_lossy().into_owned())
        .collect();
    assert_eq!(names, [format!("{}.{job}.json", expo.device_id)]);
    let tag = crate::send::TransferTag::parse(&format!("{}.{job}", expo.device_id)).expect("tag");
    assert!(TransferReceipt::succeeded(
        &fs::read_to_string(receipts_dir.join(&names[0])).expect("receipt"),
        &tag
    ));
    // Retired with the rest of the Expo state.
    assert!(matches!(
        fixture.run(LAUNCH_B),
        LegacyImportOutcome::Verified { .. }
    ));
    assert!(!receipts.exists());
}

#[test]
fn verification_fails_without_deleting_when_the_native_copy_no_longer_opens() {
    let mut fixture = Fixture::new();
    let expo = fixture.expo_account(USER, false);
    imported(fixture.run(LAUNCH_A));
    fixture
        .store
        .values
        .lock()
        .expect("values")
        .remove(&AccountPaths::new(&fixture.config.app_data_dir, USER).storage_key_name);

    assert_eq!(
        fixture.run(LAUNCH_B),
        LegacyImportOutcome::Failed {
            reason: LegacyImportFailure::VerificationFailed {
                user_id: USER.into()
            }
        }
    );
    assert!(expo.dir.join("identity.age").is_file());
}

#[test]
fn a_device_reset_or_wiped_after_the_import_still_retires_the_expo_copy() {
    // `reset_encryption` in the import launch: a new device and key replace
    // the imported ones. `delete_account`: the account directory and key are gone.
    for wipe in [false, true] {
        let mut fixture = Fixture::new();
        let expo = fixture.expo_account(USER, true);
        imported(fixture.run(LAUNCH_A));
        let paths = AccountPaths::new(&fixture.config.app_data_dir, USER);
        let account_dir = paths.root.parent().expect("parent").to_path_buf();
        fs::remove_dir_all(&paths.root).expect("remove native root");
        let mut values = fixture.store.values.lock().expect("values");
        values.remove(&paths.storage_key_name);
        if wipe {
            fs::remove_dir_all(&account_dir).expect("remove account dir");
        } else {
            let key = generate_storage_key();
            values.insert(paths.storage_key_name.clone(), key.clone().into_bytes());
            let device_id = new_id();
            let client = MlsClient::new(device_id.clone()).expect("client");
            fs::create_dir_all(&paths.root).expect("new native root");
            write_private_file(
                paths
                    .root
                    .join("identity.age")
                    .to_string_lossy()
                    .into_owned(),
                encode_base64(client.export_state(key).expect("export")),
            )
            .expect("identity");
            write_private_file(
                paths
                    .root
                    .join("device.json")
                    .to_string_lossy()
                    .into_owned(),
                json!({"deviceId": device_id}).to_string(),
            )
            .expect("manifest");
        }
        drop(values);

        assert!(
            matches!(
                fixture.run(LAUNCH_B),
                LegacyImportOutcome::Verified { ref retain_secure_keys, .. }
                    if retain_secure_keys.is_empty()
            ),
            "wipe: {wipe}"
        );
        assert!(!expo.dir.exists(), "wipe: {wipe}");
        assert!(!fixture.documents().join("mls-v1").exists(), "wipe: {wipe}");
    }
}

#[tokio::test]
async fn a_sign_in_during_an_unfinished_import_never_supersedes_the_expo_identity() {
    let mut fixture = Fixture::new();
    fixture.sign_in_expo(0);
    let expo = fixture.expo_account(USER, true);
    // The copy fails (here: the native account directory cannot be created),
    // so the Expo session is not imported either.
    let account_dir = fixture
        .native_root(USER)
        .parent()
        .expect("parent")
        .to_path_buf();
    fs::create_dir_all(account_dir.parent().expect("accounts")).expect("accounts dir");
    fs::write(&account_dir, "not a directory").expect("blocker");
    assert!(matches!(
        fixture.run(LAUNCH_A),
        LegacyImportOutcome::Failed {
            reason: LegacyImportFailure::Storage { .. }
        }
    ));
    fs::remove_file(&account_dir).expect("unblock");

    // The user signs in again; opening encryption must not create a native
    // identity that would supersede the Expo one.
    crate::test_server::sign_in(&fixture.store);
    let core = fixture.core();
    let session = core.active_session().await.expect("session");
    assert!(matches!(
        core.device(&session, crate::device::DeviceAccess::CreateIfMissing)
            .await,
        Err(CoreError::ProtocolFailure { .. })
    ));
    assert_eq!(
        manifest_device_id(&fixture.native_root(USER)).expect("manifest"),
        None
    );
    assert_eq!(fixture.native_key(USER), None);

    // The next launch imports the Expo device, which the core then opens.
    let report = imported(fixture.run(LAUNCH_B));
    assert_eq!(
        account_result(&report, USER),
        LegacyAccountResult::Imported {
            device_id: expo.device_id.clone(),
            queued_sends: 1
        }
    );
    let device = core
        .device(&session, crate::device::DeviceAccess::CreateIfMissing)
        .await
        .expect("device");
    assert_eq!(device.device_id, expo.device_id);
}

/// Asserts a sign-in cannot create a native identity for `USER` now.
async fn identity_creation_is_refused(fixture: &Fixture) {
    crate::test_server::sign_in(&fixture.store);
    let core = fixture.core();
    let session = core.active_session().await.expect("session");
    assert!(matches!(
        core.device(&session, crate::device::DeviceAccess::CreateIfMissing)
            .await,
        Err(CoreError::ProtocolFailure { .. })
    ));
    assert_eq!(fixture.native_key(USER), None);
}

#[cfg(unix)]
#[tokio::test]
async fn a_failed_plaintext_sweep_still_keeps_the_expo_identity_pending() {
    use std::os::unix::fs::PermissionsExt;
    let mut fixture = Fixture::new();
    fixture.expo_account(USER, false);
    // Leftover plaintext that cannot be deleted: its parent is read-only.
    let caches = PathBuf::from(&fixture.install.cache_dir);
    fs::create_dir_all(caches.join("whisp-decrypted")).expect("leftover");
    fs::set_permissions(&caches, fs::Permissions::from_mode(0o555)).expect("read-only");
    let outcome = fixture.run(LAUNCH_A);
    fs::set_permissions(&caches, fs::Permissions::from_mode(0o755)).expect("writable");
    assert!(matches!(
        outcome,
        LegacyImportOutcome::Failed {
            reason: LegacyImportFailure::Storage { .. }
        }
    ));
    identity_creation_is_refused(&fixture).await;
}

#[cfg(unix)]
#[tokio::test]
async fn an_unlistable_expo_directory_blocks_every_new_identity() {
    use std::os::unix::fs::PermissionsExt;
    let mut fixture = Fixture::new();
    fixture.expo_account(USER, false);
    let mls = fixture.documents().join(LEGACY_MLS_DIR);
    fs::set_permissions(&mls, fs::Permissions::from_mode(0o000)).expect("unreadable");
    let outcome = fixture.run(LAUNCH_A);
    fs::set_permissions(&mls, fs::Permissions::from_mode(0o755)).expect("readable");
    assert!(matches!(
        outcome,
        LegacyImportOutcome::Failed {
            reason: LegacyImportFailure::Storage { .. }
        }
    ));
    identity_creation_is_refused(&fixture).await;
}

#[tokio::test]
async fn signing_out_while_the_import_retries_stays_signed_out() {
    let mut fixture = Fixture::new();
    fixture.sign_in_expo(0);
    let expo = fixture.expo_account(USER, false);
    // The key is unreadable, so the import stays pending and retries; the
    // session is imported on the first launch.
    fixture.install.secure_items =
        with_unreadable(&fixture, &[format!("whisp.mls.v1.{}", expo.name)]);
    let report = imported(fixture.run(LAUNCH_A));
    assert!(matches!(
        report.session,
        LegacySessionImport::Imported { .. }
    ));
    fixture.core().sign_out().await.expect("sign out");
    assert!(
        crate::session::read_stored(&fixture.store)
            .expect("read")
            .is_none()
    );

    // The retry must not bring the Expo sign-in back.
    let report = imported(fixture.run(LAUNCH_B));
    assert!(matches!(
        report.session,
        LegacySessionImport::Imported { .. }
    ));
    assert!(
        crate::session::read_stored(&fixture.store)
            .expect("read")
            .is_none()
    );
}

#[tokio::test]
async fn a_locked_or_unreadable_keychain_keeps_the_import_pending_for_its_accounts() {
    for secure_items in [
        LegacySecureItems::Locked,
        LegacySecureItems::Unavailable {
            reason: "errSecInternalError".into(),
        },
    ] {
        let mut fixture = Fixture::new();
        fixture.expo_account(USER, false);
        fixture.install.secure_items = secure_items.clone();
        let outcome = fixture.run(LAUNCH_A);
        assert!(
            matches!(
                outcome,
                LegacyImportOutcome::Locked
                    | LegacyImportOutcome::Failed {
                        reason: LegacyImportFailure::Storage { .. }
                    }
            ),
            "{secure_items:?}: {outcome:?}"
        );
        assert_eq!(
            LegacyImporter::new(fixture.core())
                .status()
                .expect("status"),
            LegacyImportStatus::Pending
        );
        crate::test_server::sign_in(&fixture.store);
        let core = fixture.core();
        let session = core.active_session().await.expect("session");
        assert!(
            core.device(&session, crate::device::DeviceAccess::CreateIfMissing)
                .await
                .is_err(),
            "{secure_items:?}"
        );
        assert_eq!(fixture.native_key(USER), None);
    }
}

/// The Expo items as native read them, with `keys` reported unreadable.
fn with_unreadable(fixture: &Fixture, keys: &[String]) -> LegacySecureItems {
    LegacySecureItems::Read {
        items: fixture
            .legacy_items
            .iter()
            .filter(|item| !keys.contains(&item.key))
            .cloned()
            .collect(),
        unreadable_keys: keys.to_vec(),
    }
}

#[tokio::test]
async fn an_unreadable_key_or_cookie_is_read_again_on_the_next_launch() {
    let mut fixture = Fixture::new();
    fixture.sign_in_expo(0);
    let expo = fixture.expo_account(USER, true);
    let readable = fixture.install.secure_items.clone();
    // A transient Keystore failure on the first launch.
    fixture.install.secure_items = with_unreadable(
        &fixture,
        &[format!("whisp.mls.v1.{}", expo.name), COOKIE_KEY.into()],
    );
    let report = imported(fixture.run(LAUNCH_A));
    assert_eq!(
        account_result(&report, USER),
        LegacyAccountResult::Failed {
            reason: LegacyAccountFailure::UnreadableKey
        }
    );
    assert_eq!(report.session, LegacySessionImport::Unreadable);
    // Still pending: no native identity may replace the Expo one meanwhile.
    assert!(matches!(
        read_marker(&fixture.config).expect("marker"),
        Some(Marker::Pending { .. })
    ));
    crate::test_server::sign_in(&fixture.store);
    let core = fixture.core();
    let session = core.active_session().await.expect("session");
    assert!(
        core.device(&session, crate::device::DeviceAccess::CreateIfMissing)
            .await
            .is_err()
    );

    // The next launch reads the items and imports the Expo device.
    fixture.install.secure_items = readable;
    let report = imported(fixture.run(LAUNCH_B));
    assert_eq!(
        account_result(&report, USER),
        LegacyAccountResult::Imported {
            device_id: expo.device_id.clone(),
            queued_sends: 1
        }
    );
    assert!(matches!(
        read_marker(&fixture.config).expect("marker"),
        Some(Marker::Imported { .. })
    ));
}

#[tokio::test]
async fn items_unreadable_on_every_attempt_are_given_up_after_three_launches() {
    let mut fixture = Fixture::new();
    let expo = fixture.expo_account(USER, false);
    fixture.install.secure_items =
        with_unreadable(&fixture, &[format!("whisp.mls.v1.{}", expo.name)]);
    for launch in ["launch-1", "launch-2"] {
        imported(fixture.run(launch));
        assert!(
            matches!(
                read_marker(&fixture.config).expect("marker"),
                Some(Marker::Pending { .. })
            ),
            "{launch}"
        );
    }
    let report = imported(fixture.run("launch-3"));
    assert_eq!(
        account_result(&report, USER),
        LegacyAccountResult::Failed {
            reason: LegacyAccountFailure::UnreadableKey
        }
    );
    assert!(matches!(
        read_marker(&fixture.config).expect("marker"),
        Some(Marker::Imported { .. })
    ));
    // The user can now set up encryption again; the Expo copy is retained.
    crate::test_server::sign_in(&fixture.store);
    let core = fixture.core();
    let session = core.active_session().await.expect("session");
    core.device(&session, crate::device::DeviceAccess::CreateIfMissing)
        .await
        .expect("a new device");
    assert!(expo.dir.join("identity.age").is_file());

    // A secure-storage read that keeps failing is given up the same way.
    let mut fixture = Fixture::new();
    fixture.expo_account(USER, false);
    fixture.install.secure_items = LegacySecureItems::Unavailable {
        reason: "errSecInternalError".into(),
    };
    for launch in ["launch-1", "launch-2"] {
        assert!(matches!(
            fixture.run(launch),
            LegacyImportOutcome::Failed {
                reason: LegacyImportFailure::Storage { .. }
            }
        ));
    }
    let report = imported(fixture.run("launch-3"));
    assert_eq!(
        account_result(&report, USER),
        LegacyAccountResult::Failed {
            reason: LegacyAccountFailure::UnreadableKey
        }
    );
    assert_eq!(report.session, LegacySessionImport::Unreadable);
}

#[test]
fn plaintext_left_by_the_expo_viewer_is_deleted_immediately() {
    let fixture = Fixture::new();
    let plaintext = PathBuf::from(&fixture.install.cache_dir).join("whisp-decrypted");
    fs::create_dir_all(&plaintext).expect("dir");
    fs::write(plaintext.join("a.jpg"), b"photo").expect("plaintext");
    fixture.run(LAUNCH_A);
    assert!(!plaintext.exists());
}

#[test]
fn account_names_round_trip_and_reject_foreign_directories() {
    for id in ["user-1", "UsErIdWith+/=", "ünïcode"] {
        assert_eq!(user_id(&account_name(id)).as_deref(), Some(id));
    }
    assert_eq!(user_id("not base64!"), None);
    assert_eq!(user_id("dXNlci0x="), None);
    assert_eq!(user_id(""), None);
}

#[tokio::test]
async fn the_exported_importer_runs_and_finishes() {
    let mut fixture = Fixture::new();
    fixture.sign_in_expo(0);
    fixture.expo_account(USER, false);
    let importer = LegacyImporter::new(fixture.core());
    assert_eq!(
        importer.status().expect("status"),
        LegacyImportStatus::Pending
    );
    let report = imported(importer.run(fixture.install.clone()).await.expect("run"));
    assert_eq!(
        importer.status().expect("status"),
        LegacyImportStatus::AwaitingVerification {
            report: report.clone()
        }
    );
    // The same process never verifies its own import.
    assert!(matches!(
        importer.run(fixture.install.clone()).await.expect("run"),
        LegacyImportOutcome::Imported { .. }
    ));
}

#[test]
fn the_expo_onboarding_flag_is_carried_over_in_the_report() {
    // Expo's onboarding screen writes `SecureStore.setItemAsync("whisp_onboarding_complete", "true")`.
    let mut fixture = Fixture::new();
    fixture.sign_in_expo(0);
    fixture.set_item("whisp_onboarding_complete", "true");
    let report = imported(fixture.run(LAUNCH_A));
    assert!(report.onboarding_complete);
    // The report the marker keeps for later launches says so too.
    match fixture.run(LAUNCH_B) {
        LegacyImportOutcome::Verified { report, .. } => assert!(report.onboarding_complete),
        other => panic!("expected Verified, got {other:?}"),
    }

    // Signed in, but onboarding never finished (or the item is unreadable).
    for unreadable_keys in [Vec::new(), vec!["whisp_onboarding_complete".to_owned()]] {
        let mut fixture = Fixture::new();
        fixture.sign_in_expo(0);
        fixture.install.secure_items = LegacySecureItems::Read {
            items: fixture.legacy_items.clone(),
            unreadable_keys,
        };
        assert!(!imported(fixture.run(LAUNCH_A)).onboarding_complete);
    }
}

#[test]
fn a_report_stored_before_the_onboarding_flag_existed_still_reads() {
    let fixture = Fixture::new();
    fs::create_dir_all(&fixture.config.app_data_dir).expect("data dir");
    fs::write(
        marker_path(&fixture.config),
        json!({"state": "finished", "report": {"accounts": [], "session": {"kind": "signedOut"}}})
            .to_string(),
    )
    .expect("marker");
    match fixture.run(LAUNCH_A) {
        LegacyImportOutcome::Finished {
            report: Some(report),
        } => assert!(!report.onboarding_complete),
        other => panic!("expected Finished, got {other:?}"),
    }
}
