use super::*;
use crate::{
    SessionState, TransportSecurity,
    listeners::tests::Recorder,
    secure_store::{keys, tests::MemoryStore},
    test_server::{MockServer, Response, SESSION_COOKIE, core_at, sign_in},
};

const PROVIDER_URL: &str = "https://discord.com/oauth2/authorize?client_id=c&state=abc";

fn session_user() -> Value {
    json!({
        "session": {"id": "s", "expiresAt": "2099-01-01T00:00:00.000Z"},
        "user": {"id": "user-1", "name": "augie", "image": "https://cdn/a.png", "discordUsername": "augie#1"}
    })
}

/// Better Auth: sign-in/social sets the OAuth state cookie; get-session
/// answers only for the session token cookie.
fn auth_server() -> MockServer {
    MockServer::start(
        |request| match (request.method.as_str(), request.path.as_str()) {
            ("POST", "/api/auth/sign-in/social") => {
                Response::json(200, &json!({"url": PROVIDER_URL, "redirect": true})).with_header(
                    "Set-Cookie",
                    "better-auth.oauth_state=st%3Date; Max-Age=600; Path=/; HttpOnly",
                )
            }
            ("GET", "/api/auth/get-session") => {
                let cookie = request.header("cookie").unwrap_or_default();
                if cookie.contains("better-auth.session_token=tok.sig/=") {
                    Response::json(200, &session_user()).with_header(
                        "Set-Cookie",
                        "better-auth.session_data=cache; Max-Age=300; Path=/",
                    )
                } else {
                    Response::json(200, &Value::Null)
                }
            }
            ("POST", "/api/auth/sign-out") => Response::json(200, &json!({"success": true})),
            _ => Response::json(404, &Value::Null),
        },
    )
}

fn callback(server: &MockServer, set_cookie: &str) -> String {
    let request = server
        .requests()
        .into_iter()
        .rev()
        .find(|r| r.path == "/api/auth/sign-in/social")
        .expect("sign-in request");
    let mut url = reqwest::Url::parse(
        request.body_json()["callbackURL"]
            .as_str()
            .expect("callback"),
    )
    .expect("url");
    url.query_pairs_mut().append_pair("cookie", set_cookie);
    url.into()
}

#[tokio::test]
async fn begin_sign_in_uses_the_expo_handoff() {
    let server = auth_server();
    let root = tempfile::tempdir().expect("temp dir");
    let core = core_at(&server, root.path(), &MemoryStore::default());
    let request = core
        .begin_sign_in(AuthProvider::Discord)
        .await
        .expect("begin");
    assert_eq!(request.callback_scheme, "whisp");
    let authorize = reqwest::Url::parse(&request.authorize_url).expect("authorize url");
    assert_eq!(
        authorize.as_str().split('?').next(),
        Some(format!("{}/api/auth/expo-authorization-proxy", server.base_url).as_str())
    );
    let query: std::collections::HashMap<_, _> = authorize.query_pairs().into_owned().collect();
    assert_eq!(query["authorizationURL"], PROVIDER_URL);
    assert_eq!(query["oauthState"], "st=ate");

    let [sign_in] = server.requests().try_into().expect("one request");
    assert_eq!(sign_in.header("expo-origin"), Some("whisp://"));
    assert_eq!(sign_in.header("x-skip-oauth-proxy"), Some("true"));
    assert_eq!(sign_in.header("x-whisp-auth-client"), Some("1.6"));
    assert_eq!(sign_in.header("cookie"), None);
    let body = sign_in.body_json();
    assert_eq!(body["provider"], "discord");
    let nonce = body["callbackURL"]
        .as_str()
        .expect("url")
        .strip_prefix("whisp://auth/callback/")
        .expect("callback path");
    assert_eq!(
        uuid::Uuid::parse_str(nonce)
            .expect("attempt id")
            .get_version_num(),
        4
    );
}

#[tokio::test]
async fn begin_sign_in_opens_the_provider_directly_when_the_server_skips_the_handoff() {
    let server = MockServer::start(|request| match request.path.as_str() {
        "/api/auth/sign-in/social" => Response::json(
            200,
            &json!({"url": PROVIDER_URL, "redirect": true, "browserHandoff": false}),
        )
        .with_header(
            "Set-Cookie",
            "better-auth.oauth_state=st%3Date; Max-Age=600; Path=/; HttpOnly",
        ),
        _ => Response::json(404, &Value::Null),
    });
    let root = tempfile::tempdir().expect("temp dir");
    let core = core_at(&server, root.path(), &MemoryStore::default());
    let request = core
        .begin_sign_in(AuthProvider::Discord)
        .await
        .expect("begin");
    assert_eq!(request.authorize_url, PROVIDER_URL);
    assert_eq!(request.callback_scheme, "whisp");
}

#[tokio::test]
async fn complete_sign_in_persists_the_callback_session() {
    let server = auth_server();
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    let core = core_at(&server, root.path(), &store);
    let recorder = Arc::new(Recorder::default());
    let _subscription = core.subscribe_session(Box::new(Arc::clone(&recorder)));
    core.begin_sign_in(AuthProvider::Discord)
        .await
        .expect("begin");
    let account = core
        .complete_sign_in(callback(&server,
            "better-auth.session_token=tok.sig%2F%3D; Max-Age=604800; Path=/; HttpOnly; SameSite=Lax",
        ))
        .await
        .expect("complete");
    let expected = Account {
        id: "user-1".into(),
        name: "augie".into(),
        image_url: Some("https://cdn/a.png".into()),
        discord_username: Some("augie#1".into()),
    };
    assert_eq!(account, expected);
    assert_eq!(
        recorder.seen().last(),
        Some(&SessionState::SignedIn {
            account: expected.clone()
        })
    );

    let get_session = server.requests().pop().expect("get-session");
    assert_eq!(get_session.path, "/api/auth/get-session");
    let cookie = get_session.header("cookie").expect("cookie header");
    assert!(
        cookie.contains("better-auth.oauth_state=st=ate"),
        "{cookie}"
    );

    let bytes = store.values.lock().expect("values")[keys::SESSION].clone();
    let stored: StoredSession = serde_json::from_slice(&bytes).expect("stored session");
    assert_eq!(stored.account, expected);
    assert_eq!(
        stored.cookies["better-auth.session_token"].value,
        "tok.sig/="
    );
    assert!(stored.cookies.contains_key("better-auth.session_data"));
    // A fresh process restores the same account without the network.
    let restored = core_at(&server, root.path(), &store);
    assert_eq!(
        restored.restore_session().await,
        Ok(SessionState::SignedIn { account: expected })
    );
}

#[tokio::test]
async fn complete_sign_in_rejects_unusable_callbacks() {
    let server = auth_server();
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    let core = core_at(&server, root.path(), &store);
    for invalid in [
        "error",
        "missing",
        "foreign",
        "malformed",
        "unknown",
        "no-session",
    ] {
        core.begin_sign_in(AuthProvider::Discord)
            .await
            .expect("begin");
        let valid = callback(&server, "better-auth.session_token=tok.sig%2F%3D; Path=/");
        let base = valid.split('?').next().expect("callback path");
        let url = match invalid {
            "error" => format!("{valid}&error=access_denied"),
            "missing" => base.to_owned(),
            "foreign" => valid.replacen("whisp:", "evil:", 1),
            "malformed" => "not a url".to_owned(),
            "unknown" => callback(&server, "better-auth.session_token=other; Path=/"),
            _ => callback(&server, "better-auth.state=only-state; Path=/"),
        };
        assert!(
            matches!(
                core.complete_sign_in(url).await,
                Err(CoreError::SignInFailed { .. })
            ),
            "{invalid}"
        );
    }
    assert!(store.values.lock().expect("values").is_empty());
    assert_eq!(core.session_state(), SessionState::Unknown);
}

#[tokio::test]
async fn current_account_refreshes_and_clears_a_rejected_session() {
    let server = auth_server();
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    sign_in(&store);
    let core = core_at(&server, root.path(), &store);
    // The stored token (`token.signature`) is unknown to this server: null session.
    assert_eq!(core.current_account().await, Err(CoreError::Unauthorized));
    assert!(store.values.lock().expect("values").is_empty());
    assert_eq!(core.session_state(), SessionState::SignedOut);
    let [request] = server.requests().try_into().expect("one request");
    assert_eq!(request.header("cookie"), Some(SESSION_COOKIE));
}

#[tokio::test]
async fn sign_out_revokes_the_server_session_and_works_offline() {
    let server = auth_server();
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    sign_in(&store);
    let core = core_at(&server, root.path(), &store);
    core.sign_out().await.expect("sign out");
    let [request] = server.requests().try_into().expect("one request");
    assert_eq!(request.path, "/api/auth/sign-out");
    assert_eq!(request.header("cookie"), Some(SESSION_COOKIE));
    assert_eq!(request.header("expo-origin"), Some("whisp://"));
    assert!(store.values.lock().expect("values").is_empty());

    let base_url = server.base_url.clone();
    drop(server);
    sign_in(&store);
    let mut config = crate::config::tests::config(root.path());
    config.api_base_url = base_url;
    let offline = crate::WhispCore::new(config, Box::new(store.clone())).expect("core");
    offline.sign_out().await.expect("offline sign out");
    assert!(store.values.lock().expect("values").is_empty());
    assert_eq!(offline.session_state(), SessionState::SignedOut);
}

#[tokio::test]
async fn complete_sign_in_requires_a_pending_sign_in_and_is_one_shot() {
    let server = auth_server();
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    let core = core_at(&server, root.path(), &store);
    let valid =
        "whisp://auth/callback?cookie=better-auth.session_token%3Dtok.sig%252F%253D".to_owned();
    // A forwarded deep link without a sign-in in progress is ignored.
    assert!(matches!(
        core.complete_sign_in(valid.clone()).await,
        Err(CoreError::SignInFailed { .. })
    ));
    assert!(store.values.lock().expect("values").is_empty());
    assert!(
        !server
            .routes()
            .contains(&"GET /api/auth/get-session".to_owned())
    );

    core.begin_sign_in(AuthProvider::Discord)
        .await
        .expect("begin");
    let valid = callback(
        &server,
        "better-auth.session_token=tok.sig%2F%3D; Max-Age=604800; Path=/",
    );
    core.complete_sign_in(valid.clone())
        .await
        .expect("complete");
    // A replayed callback cannot complete a second sign-in.
    store.values.lock().expect("values").clear();
    assert!(matches!(
        core.complete_sign_in(valid).await,
        Err(CoreError::SignInFailed { .. })
    ));
    assert!(store.values.lock().expect("values").is_empty());
}

#[tokio::test]
async fn a_late_callback_cannot_complete_or_consume_the_next_sign_in() {
    let server = auth_server();
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    let core = core_at(&server, root.path(), &store);
    let cookie = "better-auth.session_token=tok.sig%2F%3D; Path=/";
    core.begin_sign_in(AuthProvider::Discord)
        .await
        .expect("first");
    let stale = callback(&server, cookie);
    core.begin_sign_in(AuthProvider::Discord)
        .await
        .expect("second");
    let current = callback(&server, cookie);
    assert!(matches!(
        core.complete_sign_in(stale).await,
        Err(CoreError::SignInFailed { .. })
    ));
    assert!(store.values.lock().expect("values").is_empty());
    assert_eq!(server.requests().len(), 2);
    core.complete_sign_in(current)
        .await
        .expect("current sign-in");
}

#[tokio::test]
async fn complete_sign_in_rejects_an_expired_pending_sign_in() {
    let server = auth_server();
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    let core = core_at(&server, root.path(), &store);
    core.begin_sign_in(AuthProvider::Discord)
        .await
        .expect("begin");
    if let Some(pending) = core.pending_sign_in.lock().expect("pending").as_mut() {
        pending.started_at -= PENDING_SIGN_IN_TTL + std::time::Duration::from_secs(1);
    }
    assert!(matches!(
        core.complete_sign_in(callback(
            &server,
            "better-auth.session_token=tok.sig%2F%3D; Path=/"
        ))
        .await,
        Err(CoreError::SignInFailed { .. })
    ));
    assert!(store.values.lock().expect("values").is_empty());
}

/// A server whose `get-session` (or `sign-out`) first runs `during`, simulating
/// another operation that changes the stored session while the request is in flight.
fn racing_server(
    store: &MemoryStore,
    during: impl Fn(&MemoryStore) + Send + Sync + 'static,
) -> MockServer {
    let store = store.clone();
    MockServer::start(move |request| {
        during(&store);
        match request.path.as_str() {
            "/api/auth/get-session" => Response::json(200, &session_user()),
            _ => Response::json(200, &json!({"success": true})),
        }
    })
}

fn stored_token(store: &MemoryStore) -> Option<String> {
    let bytes = store
        .values
        .lock()
        .expect("values")
        .get(keys::SESSION)
        .cloned()?;
    let stored: StoredSession = serde_json::from_slice(&bytes).expect("stored session");
    Some(stored.cookies["better-auth.session_token"].value.clone())
}

fn replace_token(store: &MemoryStore, token: &str) {
    let mut stored = crate::session::tests::session("better-auth.session_token", None);
    stored
        .cookies
        .get_mut("better-auth.session_token")
        .expect("token")
        .value = token.into();
    store.values.lock().expect("values").insert(
        keys::SESSION.into(),
        serde_json::to_vec(&stored).expect("encode"),
    );
}

#[tokio::test]
async fn current_account_never_writes_back_a_session_signed_out_meanwhile() {
    let store = MemoryStore::default();
    sign_in(&store);
    let server = racing_server(&store, |store| {
        store.values.lock().expect("values").clear();
    });
    let root = tempfile::tempdir().expect("temp dir");
    let core = core_at(&server, root.path(), &store);
    core.restore_session().await.expect("restore");
    assert!(core.current_account().await.is_err());
    assert!(store.values.lock().expect("values").is_empty());
}

#[tokio::test]
async fn current_account_never_overwrites_a_newer_session() {
    let store = MemoryStore::default();
    sign_in(&store);
    let server = racing_server(&store, |store| replace_token(store, "newer.session"));
    let root = tempfile::tempdir().expect("temp dir");
    let core = core_at(&server, root.path(), &store);
    assert!(matches!(
        core.current_account().await,
        Err(CoreError::AccountChanged { .. })
    ));
    assert_eq!(stored_token(&store).as_deref(), Some("newer.session"));
}

#[tokio::test]
async fn sign_out_keeps_a_session_completed_meanwhile() {
    let store = MemoryStore::default();
    sign_in(&store);
    let server = racing_server(&store, |store| replace_token(store, "newer.session"));
    let root = tempfile::tempdir().expect("temp dir");
    let core = core_at(&server, root.path(), &store);
    core.sign_out().await.expect("sign out");
    assert_eq!(stored_token(&store).as_deref(), Some("newer.session"));
}

#[tokio::test]
async fn a_stale_401_does_not_clear_a_newer_session_for_the_same_account() {
    let store = MemoryStore::default();
    sign_in(&store);
    let server = {
        let store = store.clone();
        MockServer::start(move |_| {
            replace_token(&store, "newer.session");
            Response::trpc_error(401, "UNAUTHORIZED")
        })
    };
    let root = tempfile::tempdir().expect("temp dir");
    let core = core_at(&server, root.path(), &store);
    core.restore_session().await.expect("restore");
    assert!(matches!(
        core.friends().await,
        Err(CoreError::AccountChanged { .. })
    ));
    assert_eq!(stored_token(&store).as_deref(), Some("newer.session"));
    assert!(matches!(
        core.session_state(),
        SessionState::SignedIn { .. }
    ));
}

#[tokio::test]
async fn dev_session_sign_in_stores_and_verifies_the_cookie_like_oauth() {
    let server = auth_server();
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    let core = core_at(&server, root.path(), &store);
    let recorder = Arc::new(Recorder::default());
    let _subscription = core.subscribe_session(Box::new(Arc::clone(&recorder)));
    let account = core
        .sign_in_with_dev_session("tok.sig/=".into())
        .await
        .expect("dev sign-in");
    assert_eq!(account.id, "user-1");
    assert_eq!(
        recorder.seen().last(),
        Some(&SessionState::SignedIn {
            account: account.clone()
        })
    );
    let [get_session] = server.requests().try_into().expect("one request");
    assert_eq!(get_session.path, "/api/auth/get-session");
    assert_eq!(
        get_session.header("cookie"),
        Some("better-auth.session_token=tok.sig/=")
    );

    let bytes = store.values.lock().expect("values")[keys::SESSION].clone();
    let stored: StoredSession = serde_json::from_slice(&bytes).expect("stored session");
    assert_eq!(stored.account, account);
    assert_eq!(
        stored.cookies["better-auth.session_token"].value,
        "tok.sig/="
    );
    assert!(stored.cookies.contains_key("better-auth.session_data"));
    let restored = core_at(&server, root.path(), &store);
    assert_eq!(
        restored.restore_session().await,
        Ok(SessionState::SignedIn { account })
    );
}

#[tokio::test]
async fn dev_session_sign_in_rejects_unknown_or_malformed_tokens() {
    let server = auth_server();
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    let core = core_at(&server, root.path(), &store);
    assert!(matches!(
        core.sign_in_with_dev_session("other.sig".into()).await,
        Err(CoreError::SignInFailed { .. })
    ));
    for token in ["", "tok sig", "tok.sig; better-auth.x=1", "a,b"] {
        assert!(
            matches!(
                core.sign_in_with_dev_session(token.into()).await,
                Err(CoreError::InvalidInput { ref field, .. }) if field == "session_token"
            ),
            "{token:?}"
        );
    }
    assert_eq!(server.requests().len(), 1);
    assert!(store.values.lock().expect("values").is_empty());
    assert_eq!(core.session_state(), SessionState::Unknown);
}

#[tokio::test]
async fn dev_session_sign_in_is_refused_outside_local_development() {
    let server = auth_server();
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    let cases = [
        // Release transport security, even for a private host.
        (
            "https://192.168.1.20",
            TransportSecurity::RequireHttps,
            "transport_security",
        ),
        // Development mode, but a public host.
        (
            "https://whisp.example",
            TransportSecurity::AllowCleartextForDevelopment,
            "api_base_url",
        ),
        (
            "http://8.8.8.8:3000",
            TransportSecurity::AllowCleartextForDevelopment,
            "api_base_url",
        ),
    ];
    for (url, transport, expected) in cases {
        let mut config = crate::config::tests::config(root.path());
        config.api_base_url = url.into();
        config.transport_security = transport;
        let core = crate::WhispCore::new(config, Box::new(store.clone())).expect("core");
        assert!(
            matches!(
                core.sign_in_with_dev_session("tok.sig/=".into()).await,
                Err(CoreError::InvalidInput { ref field, .. }) if field == expected
            ),
            "{url}"
        );
        assert_eq!(core.session_state(), SessionState::Unknown);
    }
    assert!(server.requests().is_empty());
    assert!(store.values.lock().expect("values").is_empty());
}
