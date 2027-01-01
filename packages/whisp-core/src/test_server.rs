//! Minimal HTTP/1.1 mock server for tests (one request per connection).
use serde_json::{Value, json};
use std::{
    collections::HashMap,
    io::{BufRead, BufReader, Read, Write},
    net::TcpListener,
    sync::{
        Arc, Mutex,
        atomic::{AtomicBool, Ordering},
    },
    thread,
    time::Duration,
};

#[derive(Debug, Clone)]
pub(crate) struct Request {
    pub method: String,
    pub path: String,
    pub query: HashMap<String, String>,
    pub headers: HashMap<String, String>,
    pub body: Vec<u8>,
}

impl Request {
    pub(crate) fn header(&self, name: &str) -> Option<&str> {
        self.headers
            .get(&name.to_ascii_lowercase())
            .map(String::as_str)
    }

    pub(crate) fn body_json(&self) -> Value {
        serde_json::from_slice(&self.body).unwrap_or(Value::Null)
    }

    /// The tRPC input (`json` field) for GET queries or POST mutations.
    pub(crate) fn input(&self) -> Value {
        let wrapped = if self.method == "GET" {
            self.query
                .get("input")
                .and_then(|text| serde_json::from_str(text).ok())
                .unwrap_or(Value::Null)
        } else {
            self.body_json()
        };
        wrapped.get("json").cloned().unwrap_or(Value::Null)
    }
}

pub(crate) struct Response {
    pub status: u16,
    pub headers: Vec<(String, String)>,
    pub body: Vec<u8>,
}

impl Response {
    pub(crate) fn json(status: u16, body: &Value) -> Self {
        Self {
            status,
            headers: vec![("Content-Type".into(), "application/json".into())],
            body: body.to_string().into_bytes(),
        }
    }

    /// A tRPC success response with an optional superjson `meta`.
    pub(crate) fn trpc(data: Value, meta: Option<Value>) -> Self {
        let mut payload = json!({ "json": data });
        if let Some(meta) = meta {
            payload["meta"] = meta;
        }
        Self::json(200, &json!({ "result": { "data": payload } }))
    }

    /// A tRPC error response.
    pub(crate) fn trpc_error(status: u16, message: &str) -> Self {
        Self::json(
            status,
            &json!({"error": {"json": {"message": message, "code": -32000, "data": {"httpStatus": status}}}}),
        )
    }

    pub(crate) fn bytes(status: u16, body: &[u8]) -> Self {
        Self {
            status,
            headers: vec![("Content-Type".into(), "application/octet-stream".into())],
            body: body.to_vec(),
        }
    }

    pub(crate) fn with_header(mut self, name: &str, value: &str) -> Self {
        self.headers.push((name.into(), value.into()));
        self
    }
}

type Handler = dyn Fn(&Request) -> Response + Send + Sync;

pub(crate) struct MockServer {
    pub base_url: String,
    requests: Arc<Mutex<Vec<Request>>>,
    stop: Arc<AtomicBool>,
    worker: Option<thread::JoinHandle<()>>,
}

impl MockServer {
    pub(crate) fn start(handler: impl Fn(&Request) -> Response + Send + Sync + 'static) -> Self {
        Self::spawn(handler, Connections::Sequential)
    }

    /// Like `start`, but each connection runs on its own thread, so a handler
    /// may block (to hold a response in flight) while other requests proceed.
    pub(crate) fn start_concurrent(
        handler: impl Fn(&Request) -> Response + Send + Sync + 'static,
    ) -> Self {
        Self::spawn(handler, Connections::Concurrent)
    }

    /// Like `start_concurrent`, but answers every request on a connection
    /// until the client closes it, so the client pools and reuses connections.
    pub(crate) fn start_keep_alive(
        handler: impl Fn(&Request) -> Response + Send + Sync + 'static,
    ) -> Self {
        Self::spawn(handler, Connections::KeepAlive)
    }

    fn spawn(
        handler: impl Fn(&Request) -> Response + Send + Sync + 'static,
        connections: Connections,
    ) -> Self {
        let listener = TcpListener::bind("127.0.0.1:0").expect("bind mock server");
        listener.set_nonblocking(true).expect("nonblocking");
        let base_url = format!("http://{}", listener.local_addr().expect("address"));
        let requests = Arc::new(Mutex::new(Vec::new()));
        let stop = Arc::new(AtomicBool::new(false));
        let handler: Arc<Handler> = Arc::new(handler);
        let worker = {
            let requests = Arc::clone(&requests);
            let stop = Arc::clone(&stop);
            thread::spawn(move || {
                while !stop.load(Ordering::SeqCst) {
                    let Ok((socket, _)) = listener.accept() else {
                        thread::sleep(Duration::from_millis(1));
                        continue;
                    };
                    let handler = Arc::clone(&handler);
                    let requests = Arc::clone(&requests);
                    match connections {
                        Connections::Sequential => serve(socket, &*handler, &requests, false),
                        Connections::Concurrent => {
                            thread::spawn(move || serve(socket, &*handler, &requests, false));
                        }
                        Connections::KeepAlive => {
                            thread::spawn(move || serve(socket, &*handler, &requests, true));
                        }
                    }
                }
            })
        };
        Self {
            base_url,
            requests,
            stop,
            worker: Some(worker),
        }
    }

    pub(crate) fn requests(&self) -> Vec<Request> {
        self.requests.lock().expect("requests").clone()
    }

    /// `METHOD path` of every request so far, in order.
    pub(crate) fn routes(&self) -> Vec<String> {
        self.requests()
            .iter()
            .map(|r| format!("{} {}", r.method, r.path))
            .collect()
    }
}

impl Drop for MockServer {
    fn drop(&mut self) {
        self.stop.store(true, Ordering::SeqCst);
        if let Some(worker) = self.worker.take() {
            let _ = worker.join();
        }
    }
}

#[derive(Clone, Copy)]
enum Connections {
    /// One connection at a time, one request each.
    Sequential,
    /// A thread per connection, one request each.
    Concurrent,
    /// A thread per connection, every request until the client closes it.
    KeepAlive,
}

/// Answers one request on `socket` (every request with `keep_alive`) and
/// records it.
fn serve(
    socket: std::net::TcpStream,
    handler: &Handler,
    requests: &Mutex<Vec<Request>>,
    keep_alive: bool,
) {
    socket.set_nonblocking(false).expect("blocking socket");
    socket
        .set_read_timeout(Some(Duration::from_secs(5)))
        .expect("timeout");
    let Ok(reading) = socket.try_clone() else {
        return;
    };
    let mut reader = BufReader::new(reading);
    let mut socket = socket;
    while let Some(request) = read_request(&mut reader) {
        let response = handler(&request);
        requests.lock().expect("requests").push(request);
        let mut head = format!(
            "HTTP/1.1 {} Mock\r\nContent-Length: {}\r\nConnection: {}\r\n",
            response.status,
            response.body.len(),
            if keep_alive { "keep-alive" } else { "close" },
        );
        for (name, value) in &response.headers {
            head.push_str(&format!("{name}: {value}\r\n"));
        }
        head.push_str("\r\n");
        let _ = socket.write_all(head.as_bytes());
        let _ = socket.write_all(&response.body);
        let _ = socket.flush();
        if !keep_alive {
            return;
        }
    }
}

fn read_request(reader: &mut BufReader<std::net::TcpStream>) -> Option<Request> {
    let mut line = String::new();
    reader.read_line(&mut line).ok()?;
    let mut parts = line.split_whitespace();
    let method = parts.next()?.to_owned();
    let target = parts.next()?.to_owned();
    let url = reqwest::Url::parse(&format!("http://mock{target}")).ok()?;
    let mut headers = HashMap::new();
    loop {
        line.clear();
        reader.read_line(&mut line).ok()?;
        if line == "\r\n" || line.is_empty() {
            break;
        }
        if let Some((name, value)) = line.split_once(':') {
            headers.insert(name.trim().to_ascii_lowercase(), value.trim().to_owned());
        }
    }
    let length: usize = headers
        .get("content-length")
        .and_then(|value| value.parse().ok())
        .unwrap_or(0);
    let mut body = vec![0; length];
    reader.read_exact(&mut body).ok()?;
    Some(Request {
        method,
        path: url.path().to_owned(),
        query: url.query_pairs().into_owned().collect(),
        headers,
        body,
    })
}

/// Resolves every host to one address: the first lookup at once, each later
/// one after `later`. A slow lookup holds a new connection open while calls
/// queue for pooled ones, so a finished call hands its connection to a
/// waiting call (hyper's pool wakes the waiter from the finishing poll).
pub(crate) struct Resolver {
    address: std::net::SocketAddr,
    later: Duration,
    lookups: std::sync::atomic::AtomicUsize,
}

impl Resolver {
    pub(crate) fn new(address: std::net::SocketAddr, later: Duration) -> Arc<Self> {
        Arc::new(Self {
            address,
            later,
            lookups: std::sync::atomic::AtomicUsize::new(0),
        })
    }
}

impl reqwest::dns::Resolve for Resolver {
    fn resolve(&self, _name: reqwest::dns::Name) -> reqwest::dns::Resolving {
        let address = self.address;
        let delay = match self.lookups.fetch_add(1, Ordering::SeqCst) {
            0 => Duration::ZERO,
            _ => self.later,
        };
        Box::pin(async move {
            tokio::time::sleep(delay).await;
            let addresses: reqwest::dns::Addrs = Box::new(std::iter::once(address));
            Ok(addresses)
        })
    }
}

/// A core pointed at `server`, with data under `root`.
pub(crate) fn core_at(
    server: &MockServer,
    root: &std::path::Path,
    store: &crate::secure_store::tests::MemoryStore,
) -> Arc<crate::WhispCore> {
    let mut config = crate::config::tests::config(root);
    config.api_base_url = server.base_url.clone();
    crate::WhispCore::new(config, Box::new(store.clone())).expect("core")
}

/// The `Cookie` header sent for `sign_in`'s stored session.
pub(crate) const SESSION_COOKIE: &str = "better-auth.session_token=token.signature";

/// Stores a live session for `session::tests::account()` (`user-1`).
pub(crate) fn sign_in(store: &crate::secure_store::tests::MemoryStore) {
    let expires = crate::session::unix_ms(std::time::SystemTime::now()) + 400 * 86_400_000;
    let stored = crate::session::tests::session("better-auth.session_token", Some(expires));
    store.values.lock().expect("values").insert(
        crate::secure_store::keys::SESSION.into(),
        serde_json::to_vec(&stored).expect("encode"),
    );
}
