//! HTTP transport to the whisp server: typed tRPC calls (superjson), Better
//! Auth endpoints, and ciphertext downloads. Credentials are passed per
//! request, never stored in the client, so accounts never share cookies.
use crate::{CoreError, superjson};
use reqwest::{Client, Response, header};
use serde::de::DeserializeOwned;
use serde_json::Value;
use std::{
    io::{Read, Write},
    path::{Path, PathBuf},
    sync::OnceLock,
    time::Duration,
};

/// Client version marker the server uses to select the current Expo-style
/// browser handoff (see `packages/auth/src/expo-oauth-proxy.ts`).
const AUTH_CLIENT_VERSION: &str = "1.6";
/// Idle pooled connections are dropped after this long, below the 5 s
/// keep-alive timeout of Node's HTTP server (`next start` and `next dev`
/// keep it). reqwest's default (90 s) reuses connections the server already
/// closed, and a request written to one fails with "the request failed".
const POOL_IDLE_TIMEOUT: Duration = Duration::from_secs(4);

pub(crate) struct Api {
    base_url: String,
    trpc_source: &'static str,
    app_version: String,
    expo_origin: String,
    allow_cleartext: bool,
    client: OnceLock<Client>,
    transfers: OnceLock<Client>,
    /// Test override for host name resolution, set before the first request.
    #[cfg(test)]
    pub(crate) resolver: OnceLock<std::sync::Arc<crate::test_server::Resolver>>,
}

/// A Better Auth endpoint response: the JSON body and every `Set-Cookie`
/// header joined with ", " (what `Headers.get("set-cookie")` returns).
pub(crate) struct AuthResponse {
    pub body: Value,
    pub set_cookie: Option<String>,
}

impl Api {
    /// Builds nothing eagerly: HTTP clients are created on first use, so the
    /// `WhispCore` constructor stays free of I/O.
    pub(crate) fn new(
        base_url: &str,
        trpc_source: &'static str,
        callback_scheme: &str,
        allow_cleartext: bool,
    ) -> Self {
        Self {
            base_url: base_url.trim_end_matches('/').to_owned(),
            trpc_source,
            app_version: String::new(),
            expo_origin: format!("{callback_scheme}://"),
            allow_cleartext,
            client: OnceLock::new(),
            transfers: OnceLock::new(),
            #[cfg(test)]
            resolver: OnceLock::new(),
        }
    }

    pub(crate) fn with_app_version(mut self, version: String) -> Self {
        self.app_version = version;
        self
    }

    pub(crate) fn base_url(&self) -> &str {
        &self.base_url
    }

    /// tRPC query: `GET /api/trpc/<path>?input={"json":...}`.
    pub(crate) async fn query<T: DeserializeOwned>(
        &self,
        cookie: &str,
        path: &str,
        input: Option<Value>,
    ) -> Result<T, CoreError> {
        let mut request = self
            .client()?
            .get(format!("{}/api/trpc/{path}", self.base_url));
        if let Some(input) = input {
            request = request.query(&[("input", superjson::encode(input).to_string())]);
        }
        self.trpc(request, cookie, path).await
    }

    /// tRPC mutation: `POST /api/trpc/<path>` with body `{"json":...}`.
    pub(crate) async fn mutate<T: DeserializeOwned>(
        &self,
        cookie: &str,
        path: &str,
        input: Value,
    ) -> Result<T, CoreError> {
        let request = self
            .client()?
            .post(format!("{}/api/trpc/{path}", self.base_url))
            .json(&superjson::encode(input));
        self.trpc(request, cookie, path).await
    }

    async fn trpc<T: DeserializeOwned>(
        &self,
        request: reqwest::RequestBuilder,
        cookie: &str,
        path: &str,
    ) -> Result<T, CoreError> {
        let mut request = request.header("x-trpc-source", self.trpc_source);
        if !self.app_version.is_empty() {
            request = request.header("x-whisp-app-version", &self.app_version);
        }
        if !cookie.is_empty() {
            request = request.header(header::COOKIE, cookie);
        }
        let response = send(request).await?;
        let body = successful_body(response, path).await?;
        let malformed = |detail: &str| CoreError::ProtocolFailure {
            operation: path.into(),
            reason: format!("the server response was not in the expected format ({detail})"),
        };
        let mut envelope: Value =
            serde_json::from_slice(&body).map_err(|_| malformed("invalid JSON"))?;
        let data = envelope
            .pointer_mut("/result/data")
            .map(Value::take)
            .ok_or_else(|| malformed("missing result.data"))?;
        let plain = superjson::decode(data).map_err(|detail| malformed(&detail))?;
        serde_json::from_value(plain).map_err(|_| malformed("unexpected shape"))
    }

    /// Better Auth `POST /api/auth/<endpoint>` with the Expo client headers.
    pub(crate) async fn auth_post(
        &self,
        cookie: &str,
        endpoint: &str,
        body: Value,
    ) -> Result<AuthResponse, CoreError> {
        let request = self
            .client()?
            .post(format!("{}/api/auth/{endpoint}", self.base_url))
            .json(&body);
        self.auth(request, cookie, endpoint).await
    }

    /// Better Auth `GET /api/auth/<endpoint>` with the Expo client headers.
    pub(crate) async fn auth_get(
        &self,
        cookie: &str,
        endpoint: &str,
    ) -> Result<AuthResponse, CoreError> {
        let request = self
            .client()?
            .get(format!("{}/api/auth/{endpoint}", self.base_url));
        self.auth(request, cookie, endpoint).await
    }

    async fn auth(
        &self,
        request: reqwest::RequestBuilder,
        cookie: &str,
        endpoint: &str,
    ) -> Result<AuthResponse, CoreError> {
        // Mirrors @better-auth/expo's fetch plugin `init`: the server copies
        // `expo-origin` into `Origin` for its trusted-origin check.
        let mut request = request
            .header("expo-origin", &self.expo_origin)
            .header("x-skip-oauth-proxy", "true")
            .header("x-whisp-auth-client", AUTH_CLIENT_VERSION);
        if !cookie.is_empty() {
            request = request.header(header::COOKIE, cookie);
        }
        // A tap just after resuming can beat network reconnection. Retry once
        // only if we failed to connect, before sending the OAuth state request.
        let response = if endpoint == "sign-in/social"
            && let Some(retry) = request.try_clone()
        {
            match request.send().await {
                Err(error) if error.is_connect() && !error.is_timeout() => {
                    tokio::time::sleep(Duration::from_millis(500)).await;
                    retry.send().await.map_err(network)?
                }
                result => result.map_err(network)?,
            }
        } else {
            send(request).await?
        };
        let cookies: Vec<&str> = response
            .headers()
            .get_all(header::SET_COOKIE)
            .iter()
            .filter_map(|value| value.to_str().ok())
            .collect();
        let set_cookie = (!cookies.is_empty()).then(|| cookies.join(", "));
        let operation = format!("auth/{endpoint}");
        let body = successful_body(response, &operation).await?;
        let body = serde_json::from_slice(&body).map_err(|_| CoreError::ProtocolFailure {
            operation,
            reason: "the server response was not valid JSON".into(),
        })?;
        Ok(AuthResponse { body, set_cookie })
    }

    /// `POST` JSON to a third-party service (no cookies, no whisp headers).
    pub(crate) async fn external_post(
        &self,
        url: &str,
        body: &Value,
    ) -> Result<Response, CoreError> {
        self.client()?
            .post(url)
            .json(body)
            .send()
            .await
            .map_err(network)
    }

    pub(crate) async fn media_response(&self, url: &str) -> Result<Response, CoreError> {
        let parsed = reqwest::Url::parse(url).map_err(|_| CoreError::ProtocolFailure {
            operation: "media download".into(),
            reason: "the media URL is invalid".into(),
        })?;
        if !(parsed.scheme() == "https" || (self.allow_cleartext && parsed.scheme() == "http")) {
            return Err(CoreError::ProtocolFailure {
                operation: "media download".into(),
                reason: "the media URL does not use https".into(),
            });
        }
        let response = send(self.transfers()?.get(parsed)).await?;
        let status = response.status().as_u16();
        if status != 200 {
            // Media URLs are capability URLs: a 401 here says nothing about the
            // session, so it must not become `Unauthorized`.
            return Err(CoreError::Server {
                operation: "media download".into(),
                status,
                reason: "The media could not be downloaded. It remains unread; retry shortly."
                    .into(),
                failure: None,
            });
        }
        Ok(response)
    }

    /// Streams `url` into the new private file `destination` (mode 0600).
    /// No cookies are sent: media URLs are capability URLs for ciphertext.
    /// Removes the partial file on any failure, and when the future is dropped
    /// (after the writer stops, so nothing is written after the removal).
    ///
    /// File writes run on a blocking worker, never on the async executor.
    /// The file is a transfer copy read right away (ciphertext is deleted
    /// after decryption, plaintext is purged at launch), so it is not flushed
    /// to stable storage: a crash loses nothing that a new download cannot
    /// replace, and every open avoids a full device flush.
    pub(crate) async fn download(&self, url: &str, destination: &Path) -> Result<(), CoreError> {
        let mut response = self.media_response(url).await?;
        let path = destination.to_path_buf();
        let (chunks, mut received) = tokio::sync::mpsc::channel::<hyper::body::Bytes>(8);
        let mut transfer = Transfer {
            destination: destination.to_path_buf(),
            writer: Some(tokio::task::spawn_blocking(move || {
                let mut file = private_file(&path)
                    .map_err(|e| CoreError::storage("media download file creation", e))?;
                while let Some(chunk) = received.blocking_recv() {
                    file.write_all(&chunk)
                        .map_err(|e| CoreError::storage("media download write", e))?;
                }
                Ok::<(), CoreError>(())
            })),
        };
        let streamed: Result<(), CoreError> = async {
            while let Some(chunk) = response.chunk().await.map_err(network)? {
                // A closed channel means the writer failed; it reports why.
                if chunks.send(chunk).await.is_err() {
                    break;
                }
            }
            Ok(())
        }
        .await;
        drop(chunks);
        let written = transfer.finish().await;
        let result = written.and(streamed);
        if result.is_err() {
            let path = destination.to_path_buf();
            let _ = tokio::task::spawn_blocking(move || std::fs::remove_file(path)).await;
        }
        result
    }

    /// Streams `url` through authenticated decryption into the new private
    /// file `plaintext`; the ciphertext is never written anywhere. At most
    /// `STREAMED_CHUNKS` network chunks wait for the decryptor, so memory
    /// stays bounded whatever the media size. Plaintext is published only
    /// after the whole stream authenticates (`decrypt_attachment_reader_sync`).
    ///
    /// A network error or a dropped future ends the stream unfinished, which
    /// the decryptor rejects like truncation, removing its partial output. A
    /// publication that completes after the future is dropped is removed.
    pub(crate) async fn download_decrypted(
        &self,
        url: &str,
        key: &str,
        plaintext: &Path,
    ) -> Result<(), CoreError> {
        let mut response = self.media_response(url).await?;
        let (chunks, received) = tokio::sync::mpsc::channel(STREAMED_CHUNKS);
        let output = plaintext.to_string_lossy().into_owned();
        let key = key.to_owned();
        let mut decryption = Decryption {
            plaintext: plaintext.to_path_buf(),
            worker: Some(tokio::task::spawn_blocking(move || {
                whisp_mls::decrypt_attachment_reader_sync(
                    StreamedChunks {
                        chunks: received,
                        current: hyper::body::Bytes::new(),
                        ended: false,
                    },
                    output,
                    key,
                )
            })),
        };
        let streamed: Result<(), CoreError> = async {
            while let Some(chunk) = response.chunk().await.map_err(network)? {
                // A closed channel means the decryptor stopped; it reports why.
                if chunks.send(Streamed::Chunk(chunk)).await.is_err() {
                    return Ok(());
                }
            }
            let _ = chunks.send(Streamed::End).await;
            Ok(())
        }
        .await;
        drop(chunks);
        let decrypted = decryption.finish().await;
        streamed.and(decrypted)
    }

    fn client(&self) -> Result<&Client, CoreError> {
        client(&self.client, |builder| {
            self.test_overrides(builder.timeout(Duration::from_secs(30)))
        })
    }

    #[cfg(test)]
    fn test_overrides(&self, builder: reqwest::ClientBuilder) -> reqwest::ClientBuilder {
        match self.resolver.get() {
            Some(resolver) => builder.dns_resolver(std::sync::Arc::clone(resolver)),
            None => builder,
        }
    }

    #[cfg(not(test))]
    fn test_overrides(&self, builder: reqwest::ClientBuilder) -> reqwest::ClientBuilder {
        builder
    }

    fn transfers(&self) -> Result<&Client, CoreError> {
        // Large videos may take longer than any fixed total timeout. Ciphertext
        // does not compress, and prefetching needs its `Content-Length`, which
        // reqwest hides on responses it decodes.
        client(&self.transfers, |builder| {
            builder
                .no_gzip()
                .connect_timeout(Duration::from_secs(30))
                .read_timeout(Duration::from_secs(60))
        })
    }
}

fn install_tls_provider() {
    static INSTALLED: OnceLock<()> = OnceLock::new();
    INSTALLED.get_or_init(|| {
        let _ = rustls::crypto::aws_lc_rs::default_provider().install_default();
    });
}

fn client(
    slot: &OnceLock<Client>,
    configure: impl FnOnce(reqwest::ClientBuilder) -> reqwest::ClientBuilder,
) -> Result<&Client, CoreError> {
    if let Some(client) = slot.get() {
        return Ok(client);
    }
    install_tls_provider();
    let client = configure(
        Client::builder()
            .redirect(reqwest::redirect::Policy::none())
            .pool_idle_timeout(POOL_IDLE_TIMEOUT),
    )
    .build()
    .map_err(|_| CoreError::ProtocolFailure {
        operation: "HTTP client setup".into(),
        reason: "the TLS configuration could not be loaded".into(),
    })?;
    Ok(slot.get_or_init(|| client))
}

/// Network chunks buffered ahead of the decryptor (each at most a few tens of
/// KiB), matching `download`.
const STREAMED_CHUNKS: usize = 8;

enum Streamed {
    Chunk(hyper::body::Bytes),
    /// The response body ended normally. A channel closed without it is an
    /// interrupted download, never a complete one.
    End,
}

/// The blocking side of `download_decrypted`: the response body as `Read`.
struct StreamedChunks {
    chunks: tokio::sync::mpsc::Receiver<Streamed>,
    current: hyper::body::Bytes,
    ended: bool,
}

impl Read for StreamedChunks {
    fn read(&mut self, buf: &mut [u8]) -> std::io::Result<usize> {
        while self.current.is_empty() {
            if self.ended {
                return Ok(0);
            }
            match self.chunks.blocking_recv() {
                Some(Streamed::Chunk(chunk)) => self.current = chunk,
                Some(Streamed::End) => self.ended = true,
                None => {
                    return Err(std::io::Error::new(
                        std::io::ErrorKind::UnexpectedEof,
                        "the media download stopped before it finished",
                    ));
                }
            }
        }
        let count = buf.len().min(self.current.len());
        buf[..count].copy_from_slice(&self.current[..count]);
        self.current = self.current.slice(count..);
        Ok(count)
    }
}

/// A `download` whose file its caller has not received yet.
struct Transfer {
    destination: PathBuf,
    writer: Option<tokio::task::JoinHandle<Result<(), CoreError>>>,
}

impl Transfer {
    async fn finish(&mut self) -> Result<(), CoreError> {
        let Some(writer) = self.writer.as_mut() else {
            return Err(CoreError::storage(
                "media download",
                "the download was already finished",
            ));
        };
        let result = writer.await;
        self.writer = None;
        result.map_err(|e| CoreError::storage("media download worker", e))?
    }
}

impl Drop for Transfer {
    /// The caller was cancelled: once the writer stops (its channel closed
    /// with the caller), remove the partial file.
    fn drop(&mut self) {
        let (Some(writer), Ok(runtime)) =
            (self.writer.take(), tokio::runtime::Handle::try_current())
        else {
            return;
        };
        let destination = std::mem::take(&mut self.destination);
        drop(runtime.spawn(async move {
            let _ = writer.await;
            let _ = tokio::task::spawn_blocking(move || std::fs::remove_file(destination)).await;
        }));
    }
}

/// A decryption whose plaintext its caller has not received yet.
pub(crate) struct Decryption {
    plaintext: PathBuf,
    worker: Option<tokio::task::JoinHandle<Result<(), whisp_mls::MlsError>>>,
}

impl Decryption {
    /// Decrypts in-memory `ciphertext` into the new file `plaintext` on a
    /// blocking worker; dropping the result before `finish` removes whatever
    /// the worker publishes.
    pub(crate) fn bytes(ciphertext: Vec<u8>, key: String, plaintext: &Path) -> Self {
        let output = plaintext.to_string_lossy().into_owned();
        Self {
            plaintext: plaintext.to_path_buf(),
            worker: Some(tokio::task::spawn_blocking(move || {
                whisp_mls::decrypt_attachment_bytes_sync(&ciphertext, output, key)
            })),
        }
    }

    pub(crate) async fn finish(&mut self) -> Result<(), CoreError> {
        let Some(worker) = self.worker.as_mut() else {
            return Err(CoreError::storage(
                "media decryption",
                "the decryption was already finished",
            ));
        };
        let result = worker.await;
        self.worker = None;
        result
            .map_err(|e| CoreError::storage("media decryption worker", e))?
            .map_err(CoreError::from)
    }
}

impl Drop for Decryption {
    /// The caller was cancelled: remove whatever the worker still publishes,
    /// so no plaintext outlives the open that asked for it.
    fn drop(&mut self) {
        let (Some(worker), Ok(runtime)) =
            (self.worker.take(), tokio::runtime::Handle::try_current())
        else {
            return;
        };
        let plaintext = std::mem::take(&mut self.plaintext);
        drop(runtime.spawn(async move {
            if let Ok(Ok(())) = worker.await {
                let _ = tokio::task::spawn_blocking(move || std::fs::remove_file(plaintext)).await;
            }
        }));
    }
}

pub(crate) fn private_file(path: &Path) -> std::io::Result<std::fs::File> {
    let mut options = std::fs::OpenOptions::new();
    options.write(true).create_new(true);
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        options.mode(0o600);
    }
    options.open(path)
}

async fn successful_body(response: Response, operation: &str) -> Result<Vec<u8>, CoreError> {
    let status = response.status().as_u16();
    // Reading the body can fail after successful headers: that is a transport failure.
    let body = response.bytes().await.map_err(network)?;
    if (200..300).contains(&status) {
        Ok(body.to_vec())
    } else {
        Err(status_error(operation, status, &body))
    }
}

/// Sends `request`. An idempotent request (GET) whose connection was closed or
/// reset before a response arrived is sent once more on a new connection: the
/// pool may hand out a connection the server is closing at that moment. Other
/// methods are never repeated, since the server may have acted on them.
async fn send(request: reqwest::RequestBuilder) -> Result<Response, CoreError> {
    let (client, request) = request.build_split();
    let request = request.map_err(network)?;
    let retry = request
        .method()
        .is_idempotent()
        .then(|| request.try_clone())
        .flatten();
    match (client.execute(request).await, retry) {
        (Err(error), Some(retry)) if closed_connection(&error) => {
            client.execute(retry).await.map_err(network)
        }
        (result, _) => result.map_err(network),
    }
}

/// The connection ended under the request: closed before the response was
/// complete, or reset. Timeouts and failed connects are not included.
fn closed_connection(error: &reqwest::Error) -> bool {
    if error.is_timeout() || error.is_connect() {
        return false;
    }
    let mut source: Option<&(dyn std::error::Error + 'static)> = Some(error);
    while let Some(current) = source {
        if let Some(hyper) = current.downcast_ref::<hyper::Error>()
            && (hyper.is_incomplete_message() || hyper.is_canceled())
        {
            return true;
        }
        if let Some(io) = current.downcast_ref::<std::io::Error>()
            && matches!(
                io.kind(),
                std::io::ErrorKind::ConnectionReset
                    | std::io::ErrorKind::ConnectionAborted
                    | std::io::ErrorKind::BrokenPipe
                    | std::io::ErrorKind::UnexpectedEof
            )
        {
            return true;
        }
        source = current.source();
    }
    false
}

/// Never includes URLs (reqwest's Display does), cookies, or raw bodies.
pub(crate) fn network(error: reqwest::Error) -> CoreError {
    let reason = if error.is_timeout() {
        "the request timed out"
    } else if error.is_connect() {
        "the connection failed"
    } else {
        "the request failed"
    };
    CoreError::Network {
        reason: reason.into(),
    }
}

/// 401 is `Unauthorized` (callers clear the session). Other statuses become
/// `Server`; only short, public 403/404/409/412 messages are passed through,
/// never validation dumps or internal errors.
pub(crate) fn status_error(operation: &str, status: u16, body: &[u8]) -> CoreError {
    if status == 401 {
        return CoreError::Unauthorized;
    }
    let body = matches!(status, 403 | 404 | 409 | 412)
        .then(|| serde_json::from_slice::<Value>(body).ok())
        .flatten();
    let failure = body
        .as_ref()
        .and_then(|body| body.pointer("/error/json/data/reason"))
        .and_then(Value::as_str)
        .and_then(crate::FailureReason::from_server);
    let message = body.and_then(|body| {
        body.pointer("/error/json/message")
            .or_else(|| body.get("message"))
            .and_then(Value::as_str)
            .filter(|text| {
                !text.is_empty() && text.len() <= 512 && !text.chars().any(char::is_control)
            })
            .map(str::to_owned)
    });
    let fallback = match status {
        403 => "This account is not allowed to do that.",
        404 | 410 => "It is no longer available. Refresh and try again.",
        409 => "The data changed on the server. Refresh and try again.",
        412 => "Encryption keys or membership need updating. Retry in a moment.",
        429 => "Too many requests. Wait a moment, then retry.",
        500..=599 => "The service is temporarily unavailable. Retry shortly.",
        _ => "The request was rejected.",
    };
    CoreError::Server {
        operation: operation.into(),
        status,
        reason: message.unwrap_or_else(|| fallback.into()),
        failure,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::{
        io::{BufRead, BufReader, Read},
        net::{TcpListener, TcpStream},
        sync::{
            Arc,
            atomic::{AtomicUsize, Ordering},
        },
    };

    #[test]
    fn tls_provider_prefers_hybrid_post_quantum_key_exchange() {
        install_tls_provider();
        let provider = rustls::crypto::CryptoProvider::get_default()
            .expect("default rustls CryptoProvider installed");
        assert_eq!(
            provider.kx_groups.first().map(|g| g.name()),
            Some(rustls::NamedGroup::X25519MLKEM768)
        );
    }

    #[test]
    fn status_errors_hide_bodies_except_short_public_messages() {
        assert_eq!(status_error("x", 401, b""), CoreError::Unauthorized);
        let forbidden = br#"{"error":{"json":{"message":"Only a recipient can clean up this whisp.","data":{"httpStatus":403}}}}"#;
        assert_eq!(
            status_error("messages.cleanupIfAllRead", 403, forbidden),
            CoreError::Server {
                operation: "messages.cleanupIfAllRead".into(),
                status: 403,
                reason: "Only a recipient can clean up this whisp.".into(),
                failure: None,
            }
        );
        let viewed = br#"{"error":{"json":{"message":"This whisp has already been viewed on your account.","data":{"httpStatus":412,"reason":"already_viewed"}}}}"#;
        assert!(matches!(
            status_error("mls.openDelivery", 412, viewed),
            CoreError::Server {
                failure: Some(crate::FailureReason::AlreadyViewed),
                ..
            }
        ));
        let before = br#"{"error":{"json":{"message":"Sent before this device joined.","data":{"httpStatus":412,"reason":"sent_before_device"}}}}"#;
        assert!(matches!(
            status_error("mls.delivery", 412, before),
            CoreError::Server {
                failure: Some(crate::FailureReason::SentBeforeDevice),
                ..
            }
        ));
        let unknown =
            br#"{"error":{"json":{"message":"Nope.","data":{"reason":"something_new"}}}}"#;
        assert!(matches!(
            status_error("mls.openDelivery", 412, unknown),
            CoreError::Server { failure: None, .. }
        ));
        let internal = br#"{"error":{"json":{"message":"relation \"user\" does not exist"}}}"#;
        assert!(matches!(
            status_error("friends.list", 500, internal),
            CoreError::Server { reason, .. } if reason == "The service is temporarily unavailable. Retry shortly."
        ));
    }

    /// A keep-alive server that answers the first request on each connection
    /// and closes the connection when the next one arrives, as a server whose
    /// keep-alive timeout fires just as a pooled connection is reused does.
    /// Returns its base URL and the number of requests it has read.
    fn closing_keep_alive_server() -> (String, Arc<AtomicUsize>) {
        let listener = TcpListener::bind("127.0.0.1:0").expect("bind");
        let base_url = format!("http://{}", listener.local_addr().expect("address"));
        let requests = Arc::new(AtomicUsize::new(0));
        let counter = Arc::clone(&requests);
        std::thread::spawn(move || {
            for stream in listener.incoming() {
                let Ok(stream) = stream else { return };
                let counter = Arc::clone(&counter);
                std::thread::spawn(move || {
                    let mut reader = BufReader::new(stream.try_clone().expect("clone"));
                    let mut writer = stream;
                    if !read_request(&mut reader) {
                        return;
                    }
                    counter.fetch_add(1, Ordering::SeqCst);
                    let body = br#"{"result":{"data":{"json":1}}}"#;
                    let head = format!(
                        "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: keep-alive\r\n\r\n",
                        body.len()
                    );
                    writer.write_all(head.as_bytes()).expect("head");
                    writer.write_all(body).expect("body");
                    if read_request(&mut reader) {
                        counter.fetch_add(1, Ordering::SeqCst);
                    }
                    // Dropping both halves closes the connection unanswered.
                });
            }
        });
        (base_url, requests)
    }

    /// Reads one request (head and `Content-Length` body); false at EOF.
    fn read_request(reader: &mut BufReader<TcpStream>) -> bool {
        let mut length = 0;
        let mut first = true;
        loop {
            let mut line = String::new();
            if reader.read_line(&mut line).unwrap_or(0) == 0 {
                return false;
            }
            if line == "\r\n" {
                break;
            }
            if first {
                first = false;
                continue;
            }
            if let Some((name, value)) = line.split_once(':')
                && name.eq_ignore_ascii_case("content-length")
            {
                length = value.trim().parse().unwrap_or(0);
            }
        }
        let mut body = vec![0; length];
        reader.read_exact(&mut body).is_ok()
    }

    #[tokio::test]
    async fn a_query_on_a_pooled_connection_the_server_closed_is_retried_once() {
        let (base_url, requests) = closing_keep_alive_server();
        let api = Api::new(&base_url, "native-ios", "whisp", true);
        assert_eq!(api.query::<i64>("", "first", None).await, Ok(1));
        // Reuses the pooled connection, which the server closes unanswered.
        assert_eq!(api.query::<i64>("", "second", None).await, Ok(1));
        assert_eq!(requests.load(Ordering::SeqCst), 3);
    }

    #[tokio::test]
    async fn a_mutation_on_a_pooled_connection_the_server_closed_is_not_repeated() {
        let (base_url, requests) = closing_keep_alive_server();
        let api = Api::new(&base_url, "native-ios", "whisp", true);
        assert_eq!(api.query::<i64>("", "first", None).await, Ok(1));
        // The server may have acted on it, so it is reported, never resent.
        assert_eq!(
            api.mutate::<i64>("", "second", Value::Null).await,
            Err(CoreError::Network {
                reason: "the request failed".into()
            })
        );
        assert_eq!(requests.load(Ordering::SeqCst), 2);
    }

    #[tokio::test]
    async fn sign_in_recovers_from_a_failed_first_lookup_before_sending_the_post() {
        struct RecoveringDns {
            address: std::net::SocketAddr,
            attempts: AtomicUsize,
        }
        impl reqwest::dns::Resolve for RecoveringDns {
            fn resolve(&self, _: reqwest::dns::Name) -> reqwest::dns::Resolving {
                let attempt = self.attempts.fetch_add(1, Ordering::SeqCst);
                let address = self.address;
                Box::pin(async move {
                    if attempt == 0 {
                        return Err(std::io::Error::from(std::io::ErrorKind::NotConnected).into());
                    }
                    let addresses: reqwest::dns::Addrs = Box::new(std::iter::once(address));
                    Ok(addresses)
                })
            }
        }
        let server = crate::test_server::MockServer::start(|_| {
            crate::test_server::Response::json(200, &Value::Null)
        });
        let resolver = Arc::new(RecoveringDns {
            address: server
                .base_url
                .trim_start_matches("http://")
                .parse()
                .unwrap(),
            attempts: AtomicUsize::new(0),
        });
        let api = Api::new("http://whisp.test", "native-android", "whisp", true);
        client(&api.client, |builder| {
            builder.no_proxy().dns_resolver(resolver.clone())
        })
        .unwrap();
        api.auth_post("", "sign-in/social", Value::Null)
            .await
            .unwrap();
        assert_eq!(resolver.attempts.load(Ordering::SeqCst), 2);
        assert_eq!(server.requests().len(), 1);
    }

    #[tokio::test]
    async fn sign_in_is_never_replayed_after_the_server_received_it() {
        let (base_url, requests) = closing_keep_alive_server();
        let api = Api::new(&base_url, "native-android", "whisp", true);
        assert_eq!(api.query::<i64>("", "first", None).await, Ok(1));
        assert!(matches!(
            api.auth_post("", "sign-in/social", Value::Null).await,
            Err(CoreError::Network { .. })
        ));
        assert_eq!(requests.load(Ordering::SeqCst), 2);
    }

    #[tokio::test]
    async fn api_responses_are_requested_compressed_and_media_is_not() {
        // gzip of {"result":{"data":{"json":1}}}
        const COMPRESSED: &[u8] =
            b"\x1f\x8b\x08\x00\x00\x00\x00\x00\x02\xff\xab\x56\x2a\x4a\x2d\x2e\
            \xcd\x29\x51\xb2\xaa\x56\x4a\x49\x2c\x49\x04\xd1\x59\xc5\xf9\x79\
            \x4a\x56\x86\xb5\xb5\xb5\x00\x82\x10\xb6\x76\x1e\x00\x00\x00";
        let server = crate::test_server::MockServer::start(|request| {
            let mut response = crate::test_server::Response::bytes(200, COMPRESSED);
            if request.path == "/api/trpc/first" {
                response
                    .headers
                    .push(("Content-Encoding".into(), "gzip".into()));
            }
            response
        });
        let api = Api::new(&server.base_url, "native-ios", "whisp", true);
        assert_eq!(api.query::<i64>("", "first", None).await, Ok(1));
        let media = api
            .media_response(&format!("{}/media", server.base_url))
            .await
            .expect("media");
        assert_eq!(media.content_length(), Some(COMPRESSED.len() as u64));
        let requests = server.requests();
        assert_eq!(requests[0].header("accept-encoding"), Some("gzip"));
        assert_eq!(requests[1].header("accept-encoding"), None);
    }

    #[tokio::test]
    async fn media_download_401_is_not_a_session_failure() {
        let server = crate::test_server::MockServer::start(|_| {
            crate::test_server::Response::bytes(401, b"expired")
        });
        let root = tempfile::tempdir().expect("temp dir");
        let api = Api::new(&server.base_url, "native-ios", "whisp", true);
        let destination = root.path().join("media");
        assert!(matches!(
            api.download(&format!("{}/media", server.base_url), &destination).await,
            Err(CoreError::Server { operation, status: 401, .. }) if operation == "media download"
        ));
        assert!(!destination.exists());
    }

    /// Ciphertext of 300 KB of patterned bytes (several age chunks).
    fn sealed_media(root: &Path) -> (Vec<u8>, Vec<u8>, String) {
        let plaintext: Vec<u8> = (0..300_000).map(|i| (i % 251) as u8).collect();
        let (input, output) = (root.join("plain"), root.join("sealed"));
        std::fs::write(&input, &plaintext).expect("plaintext");
        let key = whisp_mls::encrypt_attachment_sync(
            input.to_string_lossy().into_owned(),
            output.to_string_lossy().into_owned(),
        )
        .expect("encrypt");
        let ciphertext = std::fs::read(&output).expect("ciphertext");
        std::fs::remove_file(input).expect("cleanup");
        std::fs::remove_file(output).expect("cleanup");
        (plaintext, ciphertext, key)
    }

    fn files(directory: &Path) -> Vec<String> {
        let mut names: Vec<String> = std::fs::read_dir(directory)
            .expect("list")
            .map(|entry| {
                entry
                    .expect("entry")
                    .file_name()
                    .to_string_lossy()
                    .into_owned()
            })
            .collect();
        names.sort();
        names
    }

    /// Sends a response head promising `body` plus one more byte, then the
    /// body; holds the connection until `release` is dropped, then closes it.
    fn interrupted_server(body: Vec<u8>) -> (String, std::sync::mpsc::Sender<()>) {
        let listener = TcpListener::bind("127.0.0.1:0").expect("bind");
        let base_url = format!("http://{}", listener.local_addr().expect("address"));
        let (release, released) = std::sync::mpsc::channel::<()>();
        std::thread::spawn(move || {
            let Ok((stream, _)) = listener.accept() else {
                return;
            };
            let mut reader = BufReader::new(stream.try_clone().expect("clone"));
            let mut writer = stream;
            read_request(&mut reader);
            let head = format!(
                "HTTP/1.1 200 OK\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                body.len() + 1
            );
            let _ = writer.write_all(head.as_bytes());
            let _ = writer.write_all(&body);
            let _ = writer.flush();
            let _ = released.recv();
        });
        (base_url, release)
    }

    #[tokio::test]
    async fn a_streamed_download_decrypts_without_writing_ciphertext() {
        let root = tempfile::tempdir().expect("temp dir");
        let (plaintext, ciphertext, key) = sealed_media(root.path());
        let server = crate::test_server::MockServer::start(move |_| {
            crate::test_server::Response::bytes(200, &ciphertext)
        });
        let api = Api::new(&server.base_url, "native-ios", "whisp", true);
        let output = root.path().join("opened.jpg");
        api.download_decrypted(&format!("{}/media", server.base_url), &key, &output)
            .await
            .expect("decrypt");
        assert_eq!(std::fs::read(&output).expect("plaintext"), plaintext);
        assert_eq!(files(root.path()), ["opened.jpg"]);
    }

    #[tokio::test]
    async fn a_damaged_streamed_download_publishes_nothing() {
        let root = tempfile::tempdir().expect("temp dir");
        let (_, ciphertext, key) = sealed_media(root.path());
        let mut tampered = ciphertext.clone();
        tampered[150_000] ^= 1;
        let truncated = ciphertext[..ciphertext.len() - 1].to_vec();
        for (name, body) in [("tampered", tampered), ("truncated", truncated)] {
            let server = crate::test_server::MockServer::start(move |_| {
                crate::test_server::Response::bytes(200, &body)
            });
            let api = Api::new(&server.base_url, "native-ios", "whisp", true);
            let output = root.path().join(name);
            let result = api
                .download_decrypted(&format!("{}/media", server.base_url), &key, &output)
                .await;
            assert!(
                matches!(result, Err(CoreError::ProtocolFailure { .. })),
                "{name}: {result:?}"
            );
        }
        assert!(files(root.path()).is_empty(), "{:?}", files(root.path()));
    }

    #[tokio::test]
    async fn an_interrupted_streamed_download_fails_as_a_network_error_and_publishes_nothing() {
        let root = tempfile::tempdir().expect("temp dir");
        let (_, ciphertext, key) = sealed_media(root.path());
        // Every ciphertext byte arrives, then the connection drops early.
        let (base_url, release) = interrupted_server(ciphertext);
        drop(release);
        let api = Api::new(&base_url, "native-ios", "whisp", true);
        let output = root.path().join("opened.jpg");
        let result = api
            .download_decrypted(&format!("{base_url}/media"), &key, &output)
            .await;
        assert!(
            matches!(result, Err(CoreError::Network { .. })),
            "{result:?}"
        );
        assert!(files(root.path()).is_empty(), "{:?}", files(root.path()));
    }

    #[tokio::test(flavor = "multi_thread", worker_threads = 2)]
    async fn a_cancelled_streamed_download_publishes_nothing() {
        let root = tempfile::tempdir().expect("temp dir");
        let (_, ciphertext, key) = sealed_media(root.path());
        let (base_url, release) = interrupted_server(ciphertext);
        let api = Arc::new(Api::new(&base_url, "native-ios", "whisp", true));
        let output = root.path().join("opened.jpg");
        let download = {
            let (api, output) = (Arc::clone(&api), output.clone());
            tokio::spawn(async move {
                api.download_decrypted(&format!("{base_url}/media"), &key, &output)
                    .await
            })
        };
        // Wait until the decryptor is writing, then cancel mid-stream.
        let partial = root.path().join("opened.jpg.partial");
        while !partial.exists() {
            tokio::task::yield_now().await;
        }
        download.abort();
        assert!(download.await.expect_err("cancelled").is_cancelled());
        while partial.exists() {
            tokio::task::yield_now().await;
        }
        drop(release);
        assert!(files(root.path()).is_empty(), "{:?}", files(root.path()));
    }

    #[tokio::test(flavor = "multi_thread", worker_threads = 2)]
    async fn plaintext_published_after_its_caller_is_cancelled_is_removed() {
        let root = tempfile::tempdir().expect("temp dir");
        let plaintext = root.path().join("opened.jpg");
        let (publish, published) = std::sync::mpsc::channel::<()>();
        let (wrote, written) = tokio::sync::oneshot::channel();
        let path = plaintext.clone();
        let decryption = Decryption {
            plaintext: plaintext.clone(),
            worker: Some(tokio::task::spawn_blocking(move || {
                let _ = published.recv();
                std::fs::write(path, b"secret").expect("publish");
                let _ = wrote.send(());
                Ok(())
            })),
        };
        drop(decryption);
        publish.send(()).expect("publish");
        written.await.expect("worker published");
        // The cleanup waits for the worker, then removes its output.
        while plaintext.exists() {
            tokio::task::yield_now().await;
        }
    }

    #[tokio::test(flavor = "multi_thread", worker_threads = 2)]
    async fn a_cancelled_legacy_download_leaves_no_partial_file() {
        let root = tempfile::tempdir().expect("temp dir");
        // Legacy media is plaintext: a partial file must not outlive the open.
        let (base_url, release) = interrupted_server(vec![7; 200_000]);
        let api = Arc::new(Api::new(&base_url, "native-ios", "whisp", true));
        let destination = root.path().join("legacy.jpg");
        let download = {
            let (api, destination) = (Arc::clone(&api), destination.clone());
            tokio::spawn(async move {
                api.download(&format!("{base_url}/media"), &destination)
                    .await
            })
        };
        while !destination.exists() {
            tokio::task::yield_now().await;
        }
        download.abort();
        assert!(download.await.expect_err("cancelled").is_cancelled());
        // The cleanup waits for the writer to stop, then removes its file.
        let deadline = std::time::Instant::now() + std::time::Duration::from_secs(5);
        while destination.exists() && std::time::Instant::now() < deadline {
            tokio::task::yield_now().await;
        }
        drop(release);
        assert!(files(root.path()).is_empty(), "{:?}", files(root.path()));
    }

    #[tokio::test]
    async fn an_interrupted_legacy_download_fails_as_a_network_error_and_leaves_nothing() {
        let root = tempfile::tempdir().expect("temp dir");
        let (base_url, release) = interrupted_server(vec![7; 200_000]);
        drop(release);
        let api = Api::new(&base_url, "native-ios", "whisp", true);
        let destination = root.path().join("legacy.jpg");
        let result = api
            .download(&format!("{base_url}/media"), &destination)
            .await;
        assert!(
            matches!(result, Err(CoreError::Network { .. })),
            "{result:?}"
        );
        assert!(files(root.path()).is_empty(), "{:?}", files(root.path()));
    }

    #[tokio::test(flavor = "multi_thread", worker_threads = 2)]
    async fn a_warm_decryption_cancelled_before_it_finishes_publishes_nothing() {
        let root = tempfile::tempdir().expect("temp dir");
        let (_, ciphertext, key) = sealed_media(root.path());
        let plaintext = root.path().join("opened.jpg");
        drop(Decryption::bytes(ciphertext, key, &plaintext));
        let deadline = std::time::Instant::now() + std::time::Duration::from_secs(5);
        while std::time::Instant::now() < deadline {
            tokio::task::yield_now().await;
            if files(root.path()).is_empty() && !plaintext.exists() {
                // Give a late publish a chance to appear, then check again.
                tokio::time::sleep(std::time::Duration::from_millis(50)).await;
                if files(root.path()).is_empty() {
                    return;
                }
            }
        }
        panic!("left {:?}", files(root.path()));
    }
}
