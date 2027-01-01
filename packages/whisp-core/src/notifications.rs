//! Push notifications (`notifications.*` tRPC), registering exactly like the
//! removed Expo app (`apps/expo/src/utils/push-notifications.ts` and
//! `hooks/usePushNotifications.ts` in git history).
//!
//! The server delivers pushes through Expo's push service, so the native
//! APNs/FCM device token is exchanged for an Expo push token exactly like
//! `expo-notifications`' `getExpoPushTokenAsync` (`POST
//! https://exp.host/--/api/v2/push/getExpoPushToken`) before registration.
use crate::{CoreError, Platform, WhispCore, api::network};
use serde::Deserialize;
use serde_json::{Value, json};

/// Expo's token exchange endpoint (`expo-notifications` `productionBaseUrl`).
pub(crate) const EXPO_PUSH_TOKEN_URL: &str = "https://exp.host/--/api/v2/push/getExpoPushToken";

/// What native passes after the OS issued a push token.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PushRegistration {
    /// APNs device token as lowercase hex, or the FCM registration token.
    pub device_token: String,
    pub service: PushService,
    /// Stable per-install UUID (generate once, keep in app storage).
    pub installation_id: String,
    /// Bundle ID / application ID, e.g. `whisp.chat`.
    pub app_id: String,
    /// The Expo (EAS) project ID the server's push credentials belong to.
    pub expo_project_id: String,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum PushService {
    Apns { environment: ApnsEnvironment },
    Fcm,
}

/// The `aps-environment` entitlement of the running build.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum ApnsEnvironment {
    Development,
    Production,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct NotificationPreferences {
    /// Pushes for new whisps.
    pub messages: bool,
    /// Pushes for friend requests and accepted requests.
    pub friend_activity: bool,
    /// Allow friends to replay direct whisps you send once within 2 minutes of opening.
    #[uniffi(default = true)]
    pub allow_replays: bool,
}

/// Where a tapped notification should navigate. Push data is only a hint:
/// always load the content from the server (`refresh_inbox`, `group_inbox`),
/// so an old push can never bypass a block.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum NotificationTarget {
    /// Friends list, then open the unread whisps from `sender_id` once
    /// `refresh_inbox` lists them (Expo `openMessageFromSender`).
    Whisp {
        sender_id: String,
        delivery_id: Option<String>,
    },
    /// The group screen.
    GroupWhisp { group_id: String },
    /// Friends list with the add-friends panel (incoming requests).
    FriendRequest { request_id: Option<String> },
    /// Friends list.
    FriendAccepted,
    /// A friend replayed your whisp: jump to Friends and refresh.
    Replayed { sender_id: String },
    /// Server asked this install to update before continuing.
    UpdateRequired,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Preferences {
    notify_on_messages: bool,
    notify_on_friend_activity: bool,
    #[serde(default = "allow_replays_default")]
    allow_replays: bool,
}

fn allow_replays_default() -> bool {
    true
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct ExpoTokenResponse {
    data: ExpoTokenData,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct ExpoTokenData {
    expo_push_token: String,
}

/// Parses a received notification's payload into a navigation target.
///
/// Pass the whole payload as JSON: iOS `UNNotificationContent.userInfo`
/// (Expo puts the data under `body`), Android `RemoteMessage.data` as a JSON
/// object (Expo puts the data in `body` as a JSON string), or the data object
/// itself. Returns `None` for anything that is not a whisp notification.
#[uniffi::export]
pub fn parse_notification(payload: String) -> Option<NotificationTarget> {
    let value: Value = serde_json::from_str(&payload).ok()?;
    target(&value).or_else(|| match value.get("body")? {
        Value::String(text) => target(&serde_json::from_str(text).ok()?),
        body => target(body),
    })
}

fn target(data: &Value) -> Option<NotificationTarget> {
    let text = |key: &str| {
        data.get(key)
            .and_then(Value::as_str)
            .filter(|s| !s.is_empty())
            .map(str::to_owned)
    };
    match data.get("type")?.as_str()? {
        "message" => match text("groupId") {
            Some(group_id) => Some(NotificationTarget::GroupWhisp { group_id }),
            None => Some(NotificationTarget::Whisp {
                sender_id: text("senderId")?,
                delivery_id: text("deliveryId"),
            }),
        },
        "friend_request" => Some(NotificationTarget::FriendRequest {
            request_id: text("requestId"),
        }),
        "friend_accept" => Some(NotificationTarget::FriendAccepted),
        "replay" => Some(NotificationTarget::Replayed {
            sender_id: text("senderId")?,
        }),
        "update_required" => Some(NotificationTarget::UpdateRequired),
        _ => None,
    }
}

#[whisp_core_macros::export]
impl WhispCore {
    /// Exchanges the OS push token for an Expo push token and registers it for
    /// this session (`notifications.registerPushToken`). Returns the Expo push
    /// token; keep it to call `unregister_push_token`. Call after sign-in, on
    /// every foreground activation, and whenever the OS rotates the token.
    /// Registration follows the session: sign-out revokes it on the server.
    /// Once this install has an encryption device (`prepare_device`), the
    /// registration names it, so it is only notified of whisps it can open.
    pub async fn register_push_token(
        &self,
        registration: PushRegistration,
    ) -> Result<String, CoreError> {
        validate(&registration)?;
        let epoch = self.account_epoch();
        let session = self.active_session().await?;
        let token = self.expo_push_token(&registration).await?;
        // The exchange can take a while: registering with a session replaced
        // meanwhile would move this device's pushes to that older session.
        let changed = || CoreError::AccountChanged {
            operation: "push registration".into(),
        };
        match self.active_session().await {
            Ok(current) if current.key == session.key => {}
            Ok(_) | Err(CoreError::NotSignedIn) => return Err(changed()),
            Err(other) => return Err(other),
        }
        if self.account_epoch() != epoch {
            return Err(changed());
        }
        let platform = match self.config.platform {
            Platform::Ios => "ios",
            Platform::Android => "android",
        };
        // Naming the encryption device keeps whisp pushes to whisps it can open,
        // and recording the app version lets the server swap pushes for outdated builds.
        let mut input = json!({"token": token, "platform": platform});
        if let Some(device) = self.device_input(&session).await {
            input["deviceId"] = device["deviceId"].clone();
        }
        if !self.config.app_version.is_empty() {
            input["appVersion"] = json!(self.config.app_version);
        }
        if let Some(build) = self.config.app_build {
            input["appBuild"] = json!(build);
        }
        let result = self
            .api
            .mutate::<Value>(&session.cookie, "notifications.registerPushToken", input)
            .await;
        self.authorized(&session, result).await?;
        Ok(token)
    }

    /// Stops pushes to this Expo push token for this session (for example
    /// when the user turns notifications off in system settings).
    pub async fn unregister_push_token(&self, expo_push_token: String) -> Result<(), CoreError> {
        if !is_expo_token(&expo_push_token) {
            return Err(CoreError::input(
                "expo_push_token",
                "must be the token register_push_token returned",
            ));
        }
        let session = self.active_session().await?;
        let result = self
            .api
            .mutate::<Value>(
                &session.cookie,
                "notifications.removePushToken",
                json!({"token": expo_push_token}),
            )
            .await;
        self.authorized(&session, result).await.map(drop)
    }

    pub async fn notification_preferences(&self) -> Result<NotificationPreferences, CoreError> {
        let session = self.active_session().await?;
        let result = self
            .api
            .query::<Preferences>(&session.cookie, "notifications.getPreferences", None)
            .await;
        let preferences = self.authorized(&session, result).await?;
        Ok(NotificationPreferences {
            messages: preferences.notify_on_messages,
            friend_activity: preferences.notify_on_friend_activity,
            allow_replays: preferences.allow_replays,
        })
    }

    /// Saves notification and replay preferences.
    pub async fn set_notification_preferences(
        &self,
        preferences: NotificationPreferences,
    ) -> Result<(), CoreError> {
        let session = self.active_session().await?;
        let result = self
            .api
            .mutate::<Value>(
                &session.cookie,
                "notifications.updatePreferences",
                json!({
                    "notifyOnMessages": preferences.messages,
                    "notifyOnFriendActivity": preferences.friend_activity,
                    "allowReplays": preferences.allow_replays,
                }),
            )
            .await;
        self.authorized(&session, result).await.map(drop)
    }

    /// Refreshes what a received or tapped notification affects (Expo
    /// invalidates the same queries): the inbox and friends for whisps, plus
    /// the groups list for group whisps, and requests and friends for friend
    /// activity. Results are published to the matching listeners.
    pub async fn refresh_for_notification(
        &self,
        target: NotificationTarget,
    ) -> Result<(), CoreError> {
        match target {
            NotificationTarget::Whisp { .. } => {
                self.refresh_inbox_impl().await?;
            }
            NotificationTarget::GroupWhisp { .. } => {
                let (inbox, groups) = tokio::join!(self.refresh_inbox_impl(), self.groups());
                inbox?;
                groups?;
            }
            NotificationTarget::FriendRequest { .. } | NotificationTarget::FriendAccepted => {
                let (friends, requests) = tokio::join!(self.friends_impl(), self.friend_requests());
                friends?;
                requests?;
            }
            NotificationTarget::Replayed { .. } => {
                self.friends_impl().await?;
            }
            NotificationTarget::UpdateRequired => {}
        }
        Ok(())
    }
}

impl WhispCore {
    async fn expo_push_token(&self, registration: &PushRegistration) -> Result<String, CoreError> {
        let operation = "push token exchange";
        let (kind, development) = match registration.service {
            PushService::Apns { environment } => {
                ("apns", environment == ApnsEnvironment::Development)
            }
            PushService::Fcm => ("fcm", false),
        };
        let response = self
            .api
            .external_post(
                self.expo_push_token_url(),
                &json!({
                    "type": kind,
                    "deviceId": registration.installation_id.to_lowercase(),
                    "development": development,
                    "appId": registration.app_id,
                    "deviceToken": registration.device_token,
                    "projectId": registration.expo_project_id,
                }),
            )
            .await?;
        let status = response.status().as_u16();
        let body = response.bytes().await.map_err(network)?;
        if !(200..300).contains(&status) {
            return Err(CoreError::Server {
                operation: operation.into(),
                status,
                reason:
                    "The push service did not issue a token. Notifications stay off; retry later."
                        .into(),
                failure: None,
            });
        }
        serde_json::from_slice::<ExpoTokenResponse>(&body)
            .ok()
            .map(|response| response.data.expo_push_token)
            .filter(|token| is_expo_token(token))
            .ok_or_else(|| CoreError::ProtocolFailure {
                operation: operation.into(),
                reason: "the push service response was not in the expected format".into(),
            })
    }

    fn expo_push_token_url(&self) -> &str {
        #[cfg(test)]
        if let Some(url) = self.expo_push_token_url.get() {
            return url;
        }
        EXPO_PUSH_TOKEN_URL
    }
}

fn validate(registration: &PushRegistration) -> Result<(), CoreError> {
    let printable = |s: &str| !s.is_empty() && s.len() <= 4096 && !s.chars().any(char::is_control);
    if !printable(&registration.device_token) {
        return Err(CoreError::input(
            "device_token",
            "must be the token the OS issued",
        ));
    }
    if uuid::Uuid::try_parse(&registration.installation_id).is_err() {
        return Err(CoreError::input("installation_id", "must be a UUID"));
    }
    if !printable(&registration.app_id) || registration.app_id.len() > 255 {
        return Err(CoreError::input(
            "app_id",
            "must be the bundle or application ID",
        ));
    }
    if uuid::Uuid::try_parse(&registration.expo_project_id).is_err() {
        return Err(CoreError::input(
            "expo_project_id",
            "must be the EAS project UUID",
        ));
    }
    Ok(())
}

fn is_expo_token(token: &str) -> bool {
    (token.starts_with("ExponentPushToken[") || token.starts_with("ExpoPushToken["))
        && token.ends_with(']')
        && token.len() <= 255
}

#[cfg(test)]
#[path = "notifications_tests.rs"]
mod tests;
