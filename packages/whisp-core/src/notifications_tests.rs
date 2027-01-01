use super::*;
use crate::{
    secure_store::tests::MemoryStore,
    test_server::{MockServer, Response, SESSION_COOKIE, core_at, sign_in},
};
use std::sync::Arc;

const INSTALLATION: &str = "6F0F8A4E-5D0B-4C51-9A55-0D6F3C1F2A10";
const PROJECT: &str = "1b4e28ba-2fa1-41d2-883f-0016d3cca427";
const TOKEN: &str = "ExponentPushToken[abc123]";

fn registration(service: PushService) -> PushRegistration {
    PushRegistration {
        device_token: "a1b2c3".into(),
        service,
        installation_id: INSTALLATION.into(),
        app_id: "whisp.chat".into(),
        expo_project_id: PROJECT.into(),
    }
}

fn server(exchange_status: u16) -> MockServer {
    MockServer::start(move |request| match request.path.as_str() {
        "/--/api/v2/push/getExpoPushToken" => {
            Response::json(exchange_status, &json!({"data": {"expoPushToken": TOKEN}}))
        }
        "/api/trpc/notifications.registerPushToken" => {
            Response::trpc(json!({"success": true, "tokenId": "t1"}), None)
        }
        "/api/trpc/notifications.removePushToken" | "/api/trpc/notifications.updatePreferences" => {
            Response::trpc(json!({"success": true}), None)
        }
        "/api/trpc/notifications.getPreferences" => Response::trpc(
            json!({"notifyOnMessages": false, "notifyOnFriendActivity": true}),
            None,
        ),
        _ => Response::json(404, &Value::Null),
    })
}

fn core(server: &MockServer, root: &std::path::Path) -> Arc<WhispCore> {
    let store = MemoryStore::default();
    sign_in(&store);
    let core = core_at(server, root, &store);
    core.expo_push_token_url
        .set(format!(
            "{}/--/api/v2/push/getExpoPushToken",
            server.base_url
        ))
        .expect("override");
    core
}

#[test]
fn parses_ios_android_and_plain_payloads() {
    let data = json!({"type": "message", "messageId": "m1", "senderId": "u2", "deliveryId": "d1"});
    let expected = Some(NotificationTarget::Whisp {
        sender_id: "u2".into(),
        delivery_id: Some("d1".into()),
    });
    // Plain data object.
    assert_eq!(parse_notification(data.to_string()), expected);
    // iOS userInfo from Expo's push service: data under `body`.
    let ios =
        json!({"aps": {"alert": {"title": "New whisp"}}, "body": data, "experienceId": "@x/y"});
    assert_eq!(parse_notification(ios.to_string()), expected);
    // Android RemoteMessage.data: `body` is a JSON string.
    let android = json!({"title": "New whisp", "body": data.to_string(), "experienceId": "@x/y"});
    assert_eq!(parse_notification(android.to_string()), expected);
}

#[test]
fn parses_every_notification_type() {
    let parse = |data: Value| parse_notification(data.to_string());
    assert_eq!(
        parse(json!({"type": "message", "senderId": "u2", "groupId": "g1", "groupName": "x"})),
        Some(NotificationTarget::GroupWhisp {
            group_id: "g1".into()
        })
    );
    assert_eq!(
        parse(json!({"type": "message", "senderId": "u2"})),
        Some(NotificationTarget::Whisp {
            sender_id: "u2".into(),
            delivery_id: None
        })
    );
    assert_eq!(
        parse(json!({"type": "friend_request", "requestId": "r1"})),
        Some(NotificationTarget::FriendRequest {
            request_id: Some("r1".into())
        })
    );
    assert_eq!(
        parse(json!({"type": "friend_accept"})),
        Some(NotificationTarget::FriendAccepted)
    );
    assert_eq!(
        parse(json!({"type": "update_required"})),
        Some(NotificationTarget::UpdateRequired)
    );
    for ignored in [
        json!({"type": "message"}),
        json!({"type": "message", "senderId": ""}),
        json!({"type": "unknown"}),
        json!({"aps": {}}),
        json!([1, 2]),
    ] {
        assert_eq!(parse(ignored.clone()), None, "{ignored}");
    }
    assert_eq!(parse_notification("not json".into()), None);
}

#[tokio::test]
async fn register_exchanges_the_device_token_then_registers_the_expo_token() {
    let server = server(200);
    let root = tempfile::tempdir().expect("temp dir");
    let core = core(&server, root.path());
    let token = core
        .register_push_token(registration(PushService::Apns {
            environment: ApnsEnvironment::Development,
        }))
        .await
        .expect("register");
    assert_eq!(token, TOKEN);
    let requests = server.requests();
    assert_eq!(
        requests[0].body_json(),
        json!({
            "type": "apns",
            "deviceId": INSTALLATION.to_lowercase(),
            "development": true,
            "appId": "whisp.chat",
            "deviceToken": "a1b2c3",
            "projectId": PROJECT,
        })
    );
    assert_eq!(
        requests[0].header("cookie"),
        None,
        "no whisp cookies to Expo"
    );
    assert_eq!(
        requests[1].path,
        "/api/trpc/notifications.registerPushToken"
    );
    assert_eq!(
        requests[1].input(),
        json!({"token": TOKEN, "platform": "ios", "appVersion": "0.1.0 (1)", "appBuild": 1})
    );
    assert_eq!(requests[1].header("cookie"), Some(SESSION_COOKIE));

    core.unregister_push_token(token).await.expect("unregister");
    assert_eq!(server.requests()[2].input(), json!({"token": TOKEN}));
    assert!(matches!(
        core.unregister_push_token("a1b2c3".into()).await,
        Err(CoreError::InvalidInput { field, .. }) if field == "expo_push_token"
    ));
}

#[tokio::test]
async fn fcm_tokens_are_never_development_and_exchange_failures_register_nothing() {
    let failing = server(503);
    let root = tempfile::tempdir().expect("temp dir");
    let core = core(&failing, root.path());
    assert!(matches!(
        core.register_push_token(registration(PushService::Fcm)).await,
        Err(CoreError::Server { operation, status: 503, .. }) if operation == "push token exchange"
    ));
    let requests = failing.requests();
    assert_eq!(
        requests.len(),
        1,
        "nothing registered after a failed exchange"
    );
    assert_eq!(requests[0].body_json()["type"], "fcm");
    assert_eq!(requests[0].body_json()["development"], false);

    let mut invalid = registration(PushService::Fcm);
    invalid.installation_id = "not-a-uuid".into();
    assert!(matches!(
        core.register_push_token(invalid).await,
        Err(CoreError::InvalidInput { field, .. }) if field == "installation_id"
    ));
    let mut invalid = registration(PushService::Fcm);
    invalid.device_token = String::new();
    assert!(matches!(
        core.register_push_token(invalid).await,
        Err(CoreError::InvalidInput { field, .. }) if field == "device_token"
    ));
}

#[tokio::test]
async fn preferences_round_trip() {
    let server = server(200);
    let root = tempfile::tempdir().expect("temp dir");
    let core = core(&server, root.path());
    assert_eq!(
        core.notification_preferences().await,
        Ok(NotificationPreferences {
            messages: false,
            friend_activity: true,
            allow_replays: true,
        })
    );
    core.set_notification_preferences(NotificationPreferences {
        messages: true,
        friend_activity: false,
        allow_replays: false,
    })
    .await
    .expect("update");
    assert_eq!(
        server.requests()[1].input(),
        json!({"notifyOnMessages": true, "notifyOnFriendActivity": false, "allowReplays": false})
    );
}

#[tokio::test]
async fn friend_activity_notifications_refresh_friends_and_requests() {
    let server = MockServer::start(|request| match request.path.as_str() {
        "/api/trpc/friends.list" | "/api/trpc/friends.incomingRequests" => {
            Response::trpc(json!([]), None)
        }
        _ => Response::json(404, &Value::Null),
    });
    let root = tempfile::tempdir().expect("temp dir");
    let core = core(&server, root.path());
    core.refresh_for_notification(NotificationTarget::FriendAccepted)
        .await
        .expect("refresh");
    let mut routes = server.routes();
    routes.sort();
    assert_eq!(
        routes,
        [
            "GET /api/trpc/friends.incomingRequests",
            "GET /api/trpc/friends.list"
        ]
    );
    assert_eq!(core.friends.latest(), Some(Vec::new()));
    assert_eq!(core.friend_requests.latest(), Some(Vec::new()));
}

#[tokio::test]
async fn a_sign_in_during_the_token_exchange_registers_nothing_for_the_old_session() {
    let store = MemoryStore::default();
    sign_in(&store);
    let server = {
        let store = store.clone();
        MockServer::start(move |request| match request.path.as_str() {
            "/--/api/v2/push/getExpoPushToken" => {
                // Another account signs in while the exchange is pending.
                let mut other = crate::session::tests::session("better-auth.session_token", None);
                other.account.id = "user-2".into();
                other
                    .cookies
                    .get_mut("better-auth.session_token")
                    .expect("token")
                    .value = "other.session".into();
                crate::session::write_stored(&store, &other).expect("store");
                Response::json(200, &json!({"data": {"expoPushToken": TOKEN}}))
            }
            "/api/trpc/notifications.registerPushToken" => {
                Response::trpc(json!({"success": true, "tokenId": "t1"}), None)
            }
            _ => Response::json(404, &Value::Null),
        })
    };
    let root = tempfile::tempdir().expect("temp dir");
    let core = core_at(&server, root.path(), &store);
    core.expo_push_token_url
        .set(format!(
            "{}/--/api/v2/push/getExpoPushToken",
            server.base_url
        ))
        .expect("override");

    assert!(matches!(
        core.register_push_token(registration(PushService::Fcm))
            .await,
        Err(CoreError::AccountChanged { .. })
    ));
    assert_eq!(
        server.routes(),
        ["POST /--/api/v2/push/getExpoPushToken"],
        "no registration with the previous account's cookie"
    );
}

#[tokio::test]
async fn registration_names_this_installs_encryption_device_once_it_exists() {
    let server = server(200);
    let root = tempfile::tempdir().expect("temp dir");
    let core = core(&server, root.path());
    // base64url("user-1") without padding, as in the device tests.
    let mls = root.path().join("data/accounts/dXNlci0x/mls");
    std::fs::create_dir_all(&mls).expect("mls root");
    let device_id = "00000000-0000-4000-8000-000000000001";
    std::fs::write(
        mls.join("device.json"),
        json!({ "deviceId": device_id }).to_string(),
    )
    .expect("manifest");
    core.register_push_token(registration(PushService::Fcm))
        .await
        .expect("register");
    assert_eq!(
        server.requests()[1].input(),
        json!({"token": TOKEN, "platform": "ios", "deviceId": device_id, "appVersion": "0.1.0 (1)", "appBuild": 1})
    );
}
