//! Harness for end-to-end tests of `whisp_core` against the live local stack
//! started by `bun tooling/native-dev/cli.ts up`. Each test seeds its own users,
//! so tests are independent and may run in parallel or repeatedly.
//!
//! Environment:
//! - `NATIVE_E2E_API_URL` (default `http://localhost:3000`)
//! - `NATIVE_E2E_CA_CERT` (default `tooling/native-dev/.data/tls/ca.pem`)
//! - `NATIVE_E2E_REQUIRE_STACK=1` fails instead of skipping when the stack is down.
use serde::Deserialize;
use serde_json::{Value, json};
use std::{
    collections::HashMap,
    path::{Path, PathBuf},
    process::Command,
    sync::{Arc, Mutex},
    time::Duration,
};
use tempfile::TempDir;
use whisp_core::{
    CoreConfig, MediaKind, Platform, SecureStore, SecureStoreError, SendRequest, SendStep,
    TransferOutcome, TransportSecurity, UploadTransfer, WhispCore,
};

pub fn repo_root() -> PathBuf {
    Path::new(env!("CARGO_MANIFEST_DIR")).join("../..")
}

/// Better Auth's session cookie name for an `http://` origin.
const SESSION_COOKIE: &str = "better-auth.session_token";

/// The running local stack, or `None` (with a printed reason) when it is down.
pub struct Stack {
    pub api_url: String,
    http: reqwest::Client,
    uploads: reqwest::Client,
}

impl Stack {
    pub async fn connect() -> Option<Arc<Stack>> {
        let api_url =
            std::env::var("NATIVE_E2E_API_URL").unwrap_or_else(|_| "http://localhost:3000".into());
        let http = reqwest::Client::builder()
            .timeout(Duration::from_secs(60))
            .build()
            .expect("HTTP client");
        let healthy = http
            .get(format!("{api_url}/api/health"))
            .timeout(Duration::from_secs(5))
            .send()
            .await
            .is_ok_and(|response| response.status().is_success());
        if !healthy {
            let message = format!(
                "SKIPPED: the native-dev stack is not reachable at {api_url}. Start it with `bun tooling/native-dev/cli.ts up`, then rerun."
            );
            if std::env::var("NATIVE_E2E_REQUIRE_STACK").as_deref() == Ok("1") {
                panic!("{message}");
            }
            eprintln!("{message}");
            return None;
        }
        let ca_path = std::env::var("NATIVE_E2E_CA_CERT")
            .map(PathBuf::from)
            .unwrap_or_else(|_| repo_root().join("tooling/native-dev/.data/tls/ca.pem"));
        let ca = std::fs::read(&ca_path).unwrap_or_else(|error| {
            panic!(
                "The stack is up but its CA certificate {} is unreadable ({error}). Run `bun tooling/native-dev/cli.ts up` from this checkout or set NATIVE_E2E_CA_CERT.",
                ca_path.display()
            )
        });
        // Native transfers never follow redirects.
        let uploads = reqwest::Client::builder()
            .add_root_certificate(reqwest::Certificate::from_pem(&ca).expect("CA certificate PEM"))
            .redirect(reqwest::redirect::Policy::none())
            .timeout(Duration::from_secs(120))
            .build()
            .expect("upload client");
        Some(Arc::new(Stack {
            api_url,
            http,
            uploads,
        }))
    }

    /// Seeds users through `tooling/native-dev/cli.ts seed`. Names get a random
    /// suffix so every test run uses fresh accounts. Seeding an existing name
    /// again returns a new session for the same user.
    pub fn seed(&self, names: &[&str]) -> Vec<SeededUser> {
        let suffix = &uuid_like()[..8];
        let unique: Vec<String> = names
            .iter()
            .map(|name| format!("{name}-{suffix}"))
            .collect();
        self.seed_exact(&unique)
    }

    pub fn seed_exact(&self, names: &[String]) -> Vec<SeededUser> {
        let output = Command::new("bun")
            .arg(repo_root().join("tooling/native-dev/cli.ts"))
            .args(["seed", "--no-friends", "--users", &names.join(",")])
            .current_dir(repo_root())
            .output()
            .expect("run `bun tooling/native-dev/cli.ts seed` (is bun installed?)");
        assert!(
            output.status.success(),
            "seeding failed: {}",
            String::from_utf8_lossy(&output.stderr)
        );
        #[derive(Deserialize)]
        struct Seeded {
            users: Vec<SeededUser>,
        }
        let seeded: Seeded = serde_json::from_slice(&output.stdout).expect("seed JSON");
        seeded.users
    }

    /// Calls a tRPC procedure as `user`, the way the server's own clients do.
    /// Used for flows `whisp_core` does not wrap (friend requests, blocking).
    pub async fn trpc(&self, user: &SeededUser, path: &str, mutation: bool, input: Value) -> Value {
        let url = format!("{}/api/trpc/{path}", self.api_url);
        let request = if mutation {
            self.http.post(url).json(&json!({ "json": input }))
        } else {
            self.http
                .get(url)
                .query(&[("input", json!({ "json": input }).to_string())])
        };
        let response = request
            .header("Cookie", format!("{SESSION_COOKIE}={}", user.session_token))
            .send()
            .await
            .unwrap_or_else(|error| panic!("{path}: request failed: {error}"));
        let status = response.status();
        let body: Value = response.json().await.unwrap_or(Value::Null);
        assert!(status.is_success(), "{path} returned HTTP {status}: {body}");
        body["result"]["data"]["json"].clone()
    }

    /// `from` sends a friend request and `to` accepts it.
    pub async fn befriend(&self, from: &SeededUser, to: &SeededUser) {
        self.trpc(
            from,
            "friends.sendRequest",
            true,
            json!({ "toUserId": to.id }),
        )
        .await;
        let requests = self
            .trpc(to, "friends.incomingRequests", false, Value::Null)
            .await;
        let request_id = requests
            .as_array()
            .and_then(|rows| {
                rows.iter()
                    .find(|row| row["fromUser"]["id"] == json!(from.id))
            })
            .and_then(|row| row["requestId"].as_str())
            .unwrap_or_else(|| panic!("no incoming request from {} in {requests}", from.name))
            .to_owned();
        self.trpc(
            to,
            "friends.acceptRequest",
            true,
            json!({ "requestId": request_id }),
        )
        .await;
    }

    /// Performs an `Upload` step's transfer exactly as the native apps do:
    /// `method` to `url` with exactly `headers`, the body file streamed verbatim.
    pub async fn transfer(&self, transfer: &UploadTransfer) -> TransferOutcome {
        assert_eq!(transfer.method, "PUT");
        let body = tokio::fs::read(&transfer.body_path)
            .await
            .expect("upload body file");
        let mut request = self.uploads.put(&transfer.url).body(body);
        for header in &transfer.headers {
            request = request.header(&header.name, &header.value);
        }
        match request.send().await {
            Ok(response) => TransferOutcome::Completed {
                http_status: response.status().as_u16(),
            },
            Err(error) => {
                eprintln!("transfer failed: {error}");
                TransferOutcome::TransportError
            }
        }
    }
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SeededUser {
    pub id: String,
    pub name: String,
    pub session_token: String,
}

/// In-memory `SecureStore`, as a native Keychain/Keystore would behave unlocked.
#[derive(Default)]
pub struct MemoryStore(Mutex<HashMap<String, Vec<u8>>>);

impl SecureStore for MemoryStore {
    fn get(&self, key: String) -> Result<Option<Vec<u8>>, SecureStoreError> {
        Ok(self.0.lock().expect("store").get(&key).cloned())
    }
    fn set(&self, key: String, value: Vec<u8>) -> Result<(), SecureStoreError> {
        self.0.lock().expect("store").insert(key, value);
        Ok(())
    }
    fn delete(&self, key: String) -> Result<(), SecureStoreError> {
        self.0.lock().expect("store").remove(&key);
        Ok(())
    }
}

/// One simulated app install: its own data and cache directories and secure store.
pub struct Device {
    pub core: Arc<WhispCore>,
    pub user: SeededUser,
    _dirs: TempDir,
}

impl Device {
    pub async fn sign_in(stack: &Stack, user: &SeededUser, label: &str) -> Device {
        let dirs = tempfile::tempdir().expect("temp dir");
        let config = CoreConfig {
            api_base_url: stack.api_url.clone(),
            app_data_dir: dirs.path().join("data").display().to_string(),
            cache_dir: dirs.path().join("cache").display().to_string(),
            platform: Platform::Ios,
            app_version: "e2e".into(),
            device_name: format!("e2e {label}"),
            auth_callback_scheme: "whisp".into(),
            transport_security: TransportSecurity::AllowCleartextForDevelopment,
        };
        let core = WhispCore::new(config, Box::new(MemoryStore::default())).expect("core config");
        let account = core
            .sign_in_with_dev_session(user.session_token.clone())
            .await
            .unwrap_or_else(|error| panic!("{label}: dev sign-in failed: {error:?}"));
        assert_eq!(account.id, user.id, "{label}: signed in as the seeded user");
        core.prepare_device()
            .await
            .unwrap_or_else(|error| panic!("{label}: prepare_device failed: {error:?}"));
        Device {
            core,
            user: user.clone(),
            _dirs: dirs,
        }
    }

    /// Writes `bytes` as a capture and enqueues a photo send.
    pub async fn enqueue_photo(&self, bytes: &[u8], recipients: &[&SeededUser]) -> String {
        let capture = self
            ._dirs
            .path()
            .join(format!("capture-{}.jpg", uuid_like()));
        std::fs::write(&capture, bytes).expect("write capture");
        self.core
            .enqueue_send(SendRequest {
                source_path: capture.display().to_string(),
                media_kind: MediaKind::Photo,
                recipient_ids: recipients.iter().map(|user| user.id.clone()).collect(),
            })
            .await
            .expect("enqueue_send")
    }

    /// Drives `advance_send` the way the native worker loop does, performing
    /// compression (a byte copy, so the decrypted result must equal the
    /// capture) and the HTTP transfer itself. Returns the terminal step:
    /// `Sent`, `Blocked`, or `Failed`. Transient `RetryLater` steps are retried
    /// with a pause, as OS scheduling would.
    pub async fn drive_send(&self, stack: &Stack, job_id: &str) -> SendStep {
        let mut retries = 0;
        let mut confirmations = 0;
        for _ in 0..200 {
            let step = self
                .core
                .advance_send(job_id.to_owned())
                .await
                .unwrap_or_else(|error| panic!("advance_send failed: {error:?}"));
            match step {
                SendStep::Compress {
                    source_path,
                    output_path,
                    ..
                } => {
                    let partial = format!("{output_path}.partial");
                    std::fs::copy(&source_path, &partial).expect("compress (copy)");
                    std::fs::File::open(&partial)
                        .and_then(|file| file.sync_all())
                        .expect("fsync");
                    std::fs::rename(&partial, &output_path).expect("rename compressed output");
                }
                SendStep::Upload { transfer } => {
                    let outcome = stack.transfer(&transfer).await;
                    self.core
                        .record_transfer_result(transfer.tag.clone(), outcome)
                        .expect("record_transfer_result");
                }
                SendStep::AwaitDeliveryConfirmation => {
                    confirmations += 1;
                    assert!(confirmations <= 40, "delivery was never confirmed");
                    tokio::time::sleep(Duration::from_millis(500)).await;
                }
                SendStep::Continue => {}
                SendStep::RetryLater { reason } => {
                    retries += 1;
                    assert!(retries <= 5, "send kept failing transiently: {reason}");
                    eprintln!("RetryLater ({retries}): {reason}");
                    tokio::time::sleep(Duration::from_secs(2)).await;
                }
                terminal
                @ (SendStep::Sent | SendStep::Blocked { .. } | SendStep::Failed { .. }) => {
                    return terminal;
                }
            }
        }
        panic!("send {job_id} did not finish within 200 steps");
    }
}

/// Polls `refresh_inbox` until a whisp from `sender` with an ID not in `seen`
/// arrives. Delivery is created by the upload callback, so it can trail `Sent`
/// by a moment.
pub async fn wait_for_whisp(
    device: &Device,
    sender: &SeededUser,
    seen: &[String],
) -> whisp_core::InboxItem {
    for _ in 0..30 {
        let inbox = device.core.refresh_inbox().await.expect("refresh_inbox");
        if let Some(item) = inbox
            .into_iter()
            .find(|item| item.sender_id == sender.id && !seen.contains(&item.message_id))
        {
            return item;
        }
        tokio::time::sleep(Duration::from_millis(500)).await;
    }
    panic!(
        "{} never received a whisp from {}",
        device.user.name, sender.name
    );
}

/// Bytes with JPEG markers and random content, unique per call.
pub fn photo_bytes() -> Vec<u8> {
    let mut bytes = vec![0xFF, 0xD8, 0xFF, 0xE0];
    for _ in 0..64 {
        bytes.extend_from_slice(uuid_like().as_bytes());
    }
    bytes.extend_from_slice(&[0xFF, 0xD9]);
    bytes
}

fn uuid_like() -> String {
    // Unique enough for test names and file names; no extra dependency.
    use std::hash::{BuildHasher, Hasher};
    let mut out = String::new();
    for _ in 0..4 {
        let mut hasher = std::collections::hash_map::RandomState::new().build_hasher();
        hasher.write_u128(
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .expect("clock")
                .as_nanos(),
        );
        out.push_str(&format!("{:016x}", hasher.finish()));
    }
    out
}
