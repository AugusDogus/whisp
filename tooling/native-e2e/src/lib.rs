//! Harness for end-to-end tests of `whisp_core` against the live local stack
//! started by `bun tooling/native-dev/cli.ts up`. Each test seeds its own users,
//! so tests are independent and may run in parallel or repeatedly.
//!
//! Environment:
//! - `NATIVE_E2E_API_URL` (default `http://localhost:3000`)
//! - `NATIVE_E2E_CA_CERT` (default `tooling/native-dev/.data/tls/ca.pem`)
//! - `NATIVE_E2E_REQUIRE_STACK=1` fails instead of skipping when the stack is down.
//! - `NATIVE_E2E_TIMEOUT_SECS` (default 90): how long any one eventual outcome
//!   (a delivery, a live update, a confirmed upload) may take. See [`patience`].
//!
//! Waiting is never a fixed number of tries: [`eventually`] polls with backoff
//! until [`patience`] runs out, so a loaded machine only makes tests slower.
//! Errors that cannot be load (anything but [`transient`] ones) fail at once.
use serde::Deserialize;
use serde_json::{Value, json};
use std::{
    collections::HashMap,
    future::Future,
    path::{Path, PathBuf},
    process::Command,
    sync::{Arc, Mutex},
    time::{Duration, Instant},
};
use tempfile::TempDir;
use whisp_core::{
    CoreConfig, CoreError, MediaKind, Platform, SecureStore, SecureStoreError, SendRequest,
    SendStep, TransferOutcome, TransportSecurity, UploadTransfer, WhispCore,
};

pub fn repo_root() -> PathBuf {
    Path::new(env!("CARGO_MANIFEST_DIR")).join("../..")
}

/// Default for [`patience`]. Under heavy machine load the local stack has
/// answered single requests after 20+ s (the dev server queues requests and
/// sqld makes writers wait up to 5 s for its write lock), so an outcome that
/// takes several requests gets a generous bound. Real bugs fail long before:
/// non-transient errors fail immediately.
pub const DEFAULT_PATIENCE: Duration = Duration::from_secs(90);

/// How long one eventual outcome may take: `NATIVE_E2E_TIMEOUT_SECS`, or
/// [`DEFAULT_PATIENCE`].
pub fn patience() -> Duration {
    std::env::var("NATIVE_E2E_TIMEOUT_SECS")
        .ok()
        .and_then(|secs| secs.parse::<u64>().ok())
        .filter(|secs| *secs > 0)
        .map_or(DEFAULT_PATIENCE, Duration::from_secs)
}

/// One HTTP request of the harness itself (seeding helpers, tRPC, uploads).
fn request_timeout() -> Duration {
    patience()
}

/// The harness's HTTP clients (tRPC and uploads) start from this. Pooled
/// connections are dropped before the dev server's 5 s keep-alive closes them,
/// as in `whisp_core`, so a mutation never lands on a closing connection.
fn http_client() -> reqwest::ClientBuilder {
    reqwest::Client::builder()
        .timeout(request_timeout())
        .pool_idle_timeout(Duration::from_secs(4))
}

/// Failures a loaded but correct stack produces: the connection failed or
/// timed out, or the server was busy (HTTP 408/425/429/5xx, including 503 when
/// the database rolled back a transaction and nothing was saved). Everything
/// else is a bug and must fail the test at once.
pub fn transient(error: &CoreError) -> bool {
    match error {
        CoreError::Network { .. } => true,
        CoreError::Server { status, .. } => {
            matches!(status, 408 | 425 | 429 | 500..=599)
        }
        _ => false,
    }
}

/// What a poll of [`eventually`] saw.
pub enum Check<T> {
    Done(T),
    /// Not yet; the text says what was observed instead, for the failure message.
    NotYet(String),
}

/// Backoff for one wait: 100 ms doubling to 2 s between polls, failing once
/// [`patience`] passes without the outcome.
pub struct Backoff {
    limit: Duration,
    since: Instant,
    delay: Duration,
    polls: u32,
}

impl Default for Backoff {
    fn default() -> Self {
        Self {
            limit: patience(),
            since: Instant::now(),
            delay: Duration::from_millis(100),
            polls: 0,
        }
    }
}

impl Backoff {
    /// Sleeps before the next poll, or panics with what was `expected` and
    /// last `observed` once the wait has lasted [`patience`].
    pub async fn wait(&mut self, expected: &str, observed: &str) {
        self.polls += 1;
        let elapsed = self.since.elapsed();
        if elapsed >= self.limit {
            panic!(
                "Timed out after {:.1} s ({} checks) waiting until {expected}. Last observed: {observed}. If the machine is heavily loaded, raise NATIVE_E2E_TIMEOUT_SECS (now {} s).",
                elapsed.as_secs_f64(),
                self.polls,
                self.limit.as_secs()
            );
        }
        tokio::time::sleep(self.delay.min(self.limit - elapsed)).await;
        self.delay = (self.delay * 2).min(Duration::from_secs(2));
    }

    /// Something moved forward: the next wait starts over.
    pub fn progressed(&mut self) {
        *self = Self::default();
    }
}

/// Polls `check` with [`Backoff`] until it is done.
pub async fn eventually<T, F, Fut>(expected: &str, mut check: F) -> T
where
    F: FnMut() -> Fut,
    Fut: Future<Output = Check<T>>,
{
    let mut backoff = Backoff::default();
    loop {
        match check().await {
            Check::Done(value) => return value,
            Check::NotYet(observed) => backoff.wait(expected, &observed).await,
        }
    }
}

/// Runs a core call, retrying [`transient`] failures with backoff until
/// [`patience`] runs out; any other failure panics immediately with `what`.
pub async fn retrying<T, F, Fut>(what: &str, mut call: F) -> T
where
    F: FnMut() -> Fut,
    Fut: Future<Output = Result<T, CoreError>>,
{
    eventually(&format!("{what} succeeds"), || {
        let attempt = call();
        async move {
            match attempt.await {
                Ok(value) => Check::Done(value),
                Err(error) if transient(&error) => {
                    Check::NotYet(format!("transient failure {error:?}"))
                }
                Err(error) => panic!("{what} failed with a non-transient error: {error:?}"),
            }
        }
    })
    .await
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
        let http = http_client().build().expect("HTTP client");
        let healthy = http
            .get(format!("{api_url}/api/health"))
            // A loaded stack answers slowly; it must not be mistaken for a stopped one.
            .timeout(request_timeout())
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
        let uploads = http_client()
            .add_root_certificate(reqwest::Certificate::from_pem(&ca).expect("CA certificate PEM"))
            .redirect(reqwest::redirect::Policy::none())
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
    /// Retries HTTP 503 (the server saved nothing) and, for queries, transport
    /// failures; any other failure panics at once.
    pub async fn trpc(&self, user: &SeededUser, path: &str, mutation: bool, input: Value) -> Value {
        let url = format!("{}/api/trpc/{path}", self.api_url);
        eventually(&format!("{path} succeeds"), || {
            let request = if mutation {
                self.http.post(&url).json(&json!({ "json": input }))
            } else {
                self.http
                    .get(&url)
                    .query(&[("input", json!({ "json": input }).to_string())])
            };
            let request =
                request.header("Cookie", format!("{SESSION_COOKIE}={}", user.session_token));
            async move {
                let response = match request.send().await {
                    Ok(response) => response,
                    Err(error) if !mutation => {
                        return Check::NotYet(format!("request failed: {error}"));
                    }
                    Err(error) => panic!(
                        "{path}: request failed and the mutation may have run, so it is not retried: {error}"
                    ),
                };
                let status = response.status();
                let body: Value = response.json().await.unwrap_or(Value::Null);
                if status.is_success() {
                    Check::Done(body["result"]["data"]["json"].clone())
                } else if status == reqwest::StatusCode::SERVICE_UNAVAILABLE {
                    Check::NotYet(format!("HTTP {status}: {body}"))
                } else {
                    panic!("{path} returned HTTP {status}: {body}")
                }
            }
        })
        .await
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
        let account = retrying(&format!("{label}: dev sign-in"), || {
            core.sign_in_with_dev_session(user.session_token.clone())
        })
        .await;
        assert_eq!(account.id, user.id, "{label}: signed in as the seeded user");
        retrying(&format!("{label}: prepare_device"), || {
            core.prepare_device()
        })
        .await;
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
    /// `Sent`, `Blocked`, or `Failed`. `RetryLater`, unconfirmed deliveries,
    /// and transient errors are retried with [`Backoff`], as OS scheduling
    /// would; the wait starts over after every step that made progress.
    pub async fn drive_send(&self, stack: &Stack, job_id: &str) -> SendStep {
        let expected = format!("send {job_id} makes progress");
        let mut backoff = Backoff::default();
        for _ in 0..500 {
            let step = match self.core.advance_send(job_id.to_owned()).await {
                Ok(step) => step,
                Err(error) if transient(&error) => {
                    let observed = format!("advance_send failed transiently: {error:?}");
                    backoff.wait(&expected, &observed).await;
                    continue;
                }
                Err(error) => panic!("advance_send failed: {error:?}"),
            };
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
                    backoff.progressed();
                }
                SendStep::Upload { transfer } => {
                    let outcome = stack.transfer(&transfer).await;
                    self.core
                        .record_transfer_result(transfer.tag.clone(), outcome)
                        .expect("record_transfer_result");
                    backoff.progressed();
                }
                SendStep::Continue => backoff.progressed(),
                SendStep::AwaitDeliveryConfirmation => {
                    backoff
                        .wait(&expected, "the server had not confirmed delivery")
                        .await;
                }
                SendStep::RetryLater { reason } => {
                    eprintln!("send {job_id}: RetryLater: {reason}");
                    backoff
                        .wait(&expected, &format!("RetryLater: {reason}"))
                        .await;
                }
                terminal
                @ (SendStep::Sent | SendStep::Blocked { .. } | SendStep::Failed { .. }) => {
                    return terminal;
                }
            }
        }
        panic!("send {job_id} did not finish within 500 steps; advance_send is likely looping");
    }
}

/// Polls `refresh_inbox` until a whisp from `sender` with an ID not in `seen`
/// arrives. Delivery is created by the upload callback, so it can trail `Sent`.
pub async fn wait_for_whisp(
    device: &Device,
    sender: &SeededUser,
    seen: &[String],
) -> whisp_core::InboxItem {
    eventually(
        &format!(
            "{} lists a new whisp from {} (already seen: {seen:?})",
            device.user.name, sender.name
        ),
        || async {
            match device.core.refresh_inbox().await {
                Ok(inbox) => match inbox
                    .iter()
                    .find(|item| item.sender_id == sender.id && !seen.contains(&item.message_id))
                {
                    Some(item) => Check::Done(item.clone()),
                    None => Check::NotYet(format!("inbox {inbox:?}")),
                },
                Err(error) if transient(&error) => {
                    Check::NotYet(format!("refresh_inbox failed transiently: {error:?}"))
                }
                Err(error) => panic!("refresh_inbox failed: {error:?}"),
            }
        },
    )
    .await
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

#[cfg(test)]
mod tests {
    use super::*;
    use std::{
        io::{BufRead, BufReader, Write},
        net::TcpListener,
        sync::atomic::{AtomicUsize, Ordering},
    };

    /// A keep-alive server that answers every request with `{}`. Returns its
    /// base URL and the number of connections it has accepted.
    fn keep_alive_server() -> (String, Arc<AtomicUsize>) {
        let listener = TcpListener::bind("127.0.0.1:0").expect("bind");
        let base_url = format!("http://{}", listener.local_addr().expect("address"));
        let connections = Arc::new(AtomicUsize::new(0));
        let counter = Arc::clone(&connections);
        std::thread::spawn(move || {
            for stream in listener.incoming() {
                let Ok(stream) = stream else { return };
                counter.fetch_add(1, Ordering::SeqCst);
                std::thread::spawn(move || {
                    let mut reader = BufReader::new(stream.try_clone().expect("clone"));
                    let mut writer = stream;
                    loop {
                        let mut line = String::new();
                        loop {
                            line.clear();
                            if reader.read_line(&mut line).unwrap_or(0) == 0 {
                                return;
                            }
                            if line == "\r\n" {
                                break;
                            }
                        }
                        let response = "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: keep-alive\r\n\r\n{}";
                        if writer.write_all(response.as_bytes()).is_err() {
                            return;
                        }
                    }
                });
            }
        });
        (base_url, connections)
    }

    /// The dev server (Node) closes a keep-alive connection after 5 s idle. A
    /// request that reuses it just as it closes fails in transport, and a tRPC
    /// mutation is never retried then, so the client must drop it first.
    #[tokio::test]
    async fn a_connection_idle_near_the_servers_keep_alive_timeout_is_not_reused() {
        let (base_url, connections) = keep_alive_server();
        let client = http_client().build().expect("client");
        client.get(&base_url).send().await.expect("first request");
        tokio::time::sleep(Duration::from_millis(4_500)).await;
        client.get(&base_url).send().await.expect("second request");
        assert_eq!(connections.load(Ordering::SeqCst), 2);
    }
}
