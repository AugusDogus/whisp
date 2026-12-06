//! Friends list (`friends.list` tRPC query).
use crate::{CoreError, WhispCore};
use serde::Deserialize;

/// A friend who can receive whisps.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct Friend {
    /// User ID. Pass it in `SendRequest::recipient_ids`.
    pub id: String,
    pub name: String,
    pub image_url: Option<String>,
    /// Current streak in days; 0 when no streak is shown.
    pub streak: u32,
}

/// The `friends.list` fields whisp-core uses (the server sends more).
#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct FriendRow {
    id: String,
    name: String,
    image: Option<String>,
    #[serde(default)]
    streak: u32,
    #[serde(default)]
    should_show_streak: bool,
}

impl From<FriendRow> for Friend {
    fn from(row: FriendRow) -> Self {
        Self {
            id: row.id,
            name: row.name,
            image_url: row.image,
            // Mirrors the Expo list: a streak is only displayed when the server says so.
            streak: if row.should_show_streak {
                row.streak
            } else {
                0
            },
        }
    }
}

impl WhispCore {
    pub(crate) async fn friends_impl(&self) -> Result<Vec<Friend>, CoreError> {
        let session = self.active_session().await?;
        let rows = self
            .api
            .query::<Vec<FriendRow>>(&session.cookie, "friends.list", None)
            .await;
        let rows = self.authorized(&session, rows).await?;
        Ok(rows.into_iter().map(Friend::from).collect())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{
        SessionState,
        secure_store::tests::MemoryStore,
        test_server::{MockServer, Response, SESSION_COOKIE, core_at, sign_in},
    };
    use serde_json::json;

    fn friends_payload() -> (serde_json::Value, serde_json::Value) {
        (
            json!([
                {"id": "u2", "name": "bea", "image": "https://cdn/b.png", "discordId": "1",
                 "streak": 5, "shouldShowStreak": true, "streakDayEndsAt": "2099-01-01T00:00:00.000Z",
                 "lastActivityTimestamp": null, "lastSentOpened": null},
                {"id": "u3", "name": "cal", "image": null, "discordId": null,
                 "streak": 2, "shouldShowStreak": false, "streakDayEndsAt": null,
                 "lastActivityTimestamp": "2024-02-29T12:34:56.789Z", "lastSentOpened": true}
            ]),
            json!({"values": {
                "0.streakDayEndsAt": ["Date"],
                "1.lastActivityTimestamp": ["Date"],
                "0.lastSentOpened": ["undefined"]
            }}),
        )
    }

    #[tokio::test]
    async fn friends_maps_the_superjson_list_with_this_accounts_cookie() {
        let server = MockServer::start(|request| match request.path.as_str() {
            "/api/trpc/friends.list" => {
                let (json, meta) = friends_payload();
                Response::trpc(json, Some(meta))
            }
            _ => Response::json(404, &serde_json::Value::Null),
        });
        let root = tempfile::tempdir().expect("temp dir");
        let store = MemoryStore::default();
        sign_in(&store);
        let core = core_at(&server, root.path(), &store);
        assert_eq!(
            core.friends().await,
            Ok(vec![
                Friend {
                    id: "u2".into(),
                    name: "bea".into(),
                    image_url: Some("https://cdn/b.png".into()),
                    streak: 5,
                },
                Friend {
                    id: "u3".into(),
                    name: "cal".into(),
                    image_url: None,
                    streak: 0,
                },
            ])
        );
        let [request] = server.requests().try_into().expect("one request");
        assert_eq!(request.method, "GET");
        assert!(request.query.is_empty(), "no input for an input-less query");
        assert_eq!(request.header("cookie"), Some(SESSION_COOKIE));
        assert_eq!(request.header("x-trpc-source"), Some("native-ios"));
    }

    #[tokio::test]
    async fn server_failures_map_to_typed_errors_and_keep_the_session() {
        let server =
            MockServer::start(|_| Response::trpc_error(500, "relation \"user\" does not exist"));
        let root = tempfile::tempdir().expect("temp dir");
        let store = MemoryStore::default();
        sign_in(&store);
        let core = core_at(&server, root.path(), &store);
        assert!(matches!(
            core.friends().await,
            Err(CoreError::Server { operation, status: 500, reason })
                if operation == "friends.list" && !reason.contains("relation")
        ));
        assert!(!store.values.lock().expect("values").is_empty());

        let malformed = MockServer::start(|_| {
            Response::json(200, &json!({"result": {"data": {"json": [{"id": 1}]}}}))
        });
        let core = core_at(&malformed, root.path(), &store);
        assert!(matches!(
            core.friends().await,
            Err(CoreError::ProtocolFailure { operation, .. }) if operation == "friends.list"
        ));

        let offline_url = malformed.base_url.clone();
        drop(malformed);
        let mut config = crate::config::tests::config(root.path());
        config.api_base_url = offline_url;
        let offline = crate::WhispCore::new(config, Box::new(store.clone())).expect("core");
        assert!(matches!(
            offline.friends().await,
            Err(CoreError::Network { .. })
        ));
        assert!(!store.values.lock().expect("values").is_empty());
    }

    #[tokio::test]
    async fn unauthorized_clears_the_session_and_publishes_signed_out() {
        let server = MockServer::start(|_| Response::trpc_error(401, "UNAUTHORIZED"));
        let root = tempfile::tempdir().expect("temp dir");
        let store = MemoryStore::default();
        sign_in(&store);
        let core = core_at(&server, root.path(), &store);
        core.restore_session().await.expect("restore");
        assert_eq!(core.friends().await, Err(CoreError::Unauthorized));
        assert!(store.values.lock().expect("values").is_empty());
        assert_eq!(core.session_state(), SessionState::SignedOut);
        assert_eq!(core.friends().await, Err(CoreError::NotSignedIn));
    }
}
