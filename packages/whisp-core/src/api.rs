//! HTTP transport to the whisp server: typed tRPC calls (superjson), Better
//! Auth endpoints, and ciphertext downloads. Credentials are passed per
//! request, never stored in the client, so accounts never share cookies.
use crate::{CoreError, superjson};
use reqwest::{Client, Response, header};
use serde::de::DeserializeOwned;
use serde_json::Value;
use std::{io::Write, path::Path, sync::OnceLock, time::Duration};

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
    expo_origin: String,
    allow_cleartext: bool,
    client: OnceLock<Client>,
    transfers: OnceLock<Client>,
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
            expo_origin: format!("{callback_scheme}://"),
            allow_cleartext,
            client: OnceLock::new(),
            transfers: OnceLock::new(),
        }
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
        let response = send(request).await?;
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

    /// Streams `url` into the new private file `destination` (mode 0600).
    /// No cookies are sent: media URLs are capability URLs for ciphertext.
    /// Removes the partial file on any failure.
    pub(crate) async fn download(&self, url: &str, destination: &Path) -> Result<(), CoreError> {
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
        let mut response = send(self.transfers()?.get(parsed)).await?;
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
        let mut file = private_file(destination)
            .map_err(|e| CoreError::storage("media download file creation", e))?;
        let result: Result<(), CoreError> = async {
            while let Some(chunk) = response.chunk().await.map_err(network)? {
                file.write_all(&chunk)
                    .map_err(|e| CoreError::storage("media download write", e))?;
            }
            file.sync_all()
                .map_err(|e| CoreError::storage("media download flush", e))
        }
        .await;
        if result.is_err() {
            let _ = std::fs::remove_file(destination);
        }
        result
    }

    fn client(&self) -> Result<&Client, CoreError> {
        client(&self.client, |builder| {
            builder.timeout(Duration::from_secs(30))
        })
    }

    fn transfers(&self) -> Result<&Client, CoreError> {
        // Large videos may take longer than any fixed total timeout.
        client(&self.transfers, |builder| {
            builder
                .connect_timeout(Duration::from_secs(30))
                .read_timeout(Duration::from_secs(60))
        })
    }
}

fn client(
    slot: &OnceLock<Client>,
    configure: impl FnOnce(reqwest::ClientBuilder) -> reqwest::ClientBuilder,
) -> Result<&Client, CoreError> {
    if let Some(client) = slot.get() {
        return Ok(client);
    }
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

fn private_file(path: &Path) -> std::io::Result<std::fs::File> {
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
}
