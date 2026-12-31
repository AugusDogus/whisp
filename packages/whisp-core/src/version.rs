//! Server-driven minimum supported build check (`app.status`).
use crate::{CoreError, Platform, WhispCore};
use serde::Deserialize;
use serde_json::json;

/// Whether this install is still supported or must update before continuing.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum AppUpdatePolicy {
    /// This build is supported.
    Supported,
    /// This build is below the server's minimum supported version.
    UpdateRequired {
        min_build: u32,
        update_url: String,
        message: String,
    },
}

#[derive(Deserialize)]
#[serde(tag = "status", rename_all = "snake_case")]
enum StatusResponse {
    Supported,
    #[serde(rename_all = "camelCase")]
    UpdateRequired {
        min_build: u32,
        update_url: String,
        message: String,
    },
}

#[whisp_core_macros::export]
impl WhispCore {
    /// Checks whether this build is still supported (`app.status`). Safe to call
    /// signed out or signed in; servers that predate `app.status` (HTTP 404)
    /// are treated as `Supported`.
    pub async fn check_app_version(&self) -> Result<AppUpdatePolicy, CoreError> {
        let platform = match self.config.platform {
            Platform::Ios => "ios",
            Platform::Android => "android",
        };
        let mut input = json!({ "platform": platform });
        if let Some(build) = self.config.app_build {
            input["build"] = json!(build);
        }
        match self
            .api
            .query::<StatusResponse>("", "app.status", Some(input))
            .await
        {
            Ok(StatusResponse::Supported) => Ok(AppUpdatePolicy::Supported),
            Ok(StatusResponse::UpdateRequired {
                min_build,
                update_url,
                message,
            }) => Ok(AppUpdatePolicy::UpdateRequired {
                min_build,
                update_url,
                message,
            }),
            Err(CoreError::Server { status: 404, .. }) => Ok(AppUpdatePolicy::Supported),
            Err(error) => Err(error),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{
        secure_store::tests::MemoryStore,
        test_server::{MockServer, Response, core_at},
    };
    use serde_json::Value;

    #[tokio::test]
    async fn check_app_version_maps_supported_update_required_and_legacy_404() {
        let server = MockServer::start(|request| {
            assert_eq!(request.header("x-whisp-app-version"), Some("0.1.0 (1)"));
            match request.path.as_str() {
                "/api/trpc/app.status" => Response::trpc(
                    json!({
                        "status": "update_required",
                        "minBuild": 1040,
                        "updateUrl": "itms-beta://",
                        "message": "Update whisp to continue.",
                    }),
                    None,
                ),
                _ => Response::json(404, &Value::Null),
            }
        });
        let root = tempfile::tempdir().expect("temp dir");
        let store = MemoryStore::default();
        let core = core_at(&server, root.path(), &store);

        let policy = core.check_app_version().await.expect("check");
        assert_eq!(
            policy,
            AppUpdatePolicy::UpdateRequired {
                min_build: 1040,
                update_url: "itms-beta://".into(),
                message: "Update whisp to continue.".into(),
            }
        );
        let input = server.requests()[0].input();
        assert_eq!(input, json!({ "platform": "ios", "build": 1 }));

        // Pre-policy server returning 404 is treated as Supported.
        let legacy = MockServer::start(|_| Response::trpc_error(404, "No procedure found on path"));
        let legacy_core = core_at(&legacy, root.path(), &store);
        assert_eq!(
            legacy_core.check_app_version().await.expect("legacy"),
            AppUpdatePolicy::Supported
        );
    }
}
