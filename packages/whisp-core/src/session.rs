//! Account session: Better Auth cookie handoff mirrored from `@better-auth/expo`.
use crate::{CoreError, SecureStore, WhispCore, client::blocking, secure_store::keys};
use serde::{Deserialize, Serialize};
use std::{collections::BTreeMap, sync::Arc, time::SystemTime};

/// The signed-in whisp user.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
#[serde(rename_all = "camelCase")]
pub struct Account {
    pub id: String,
    pub name: String,
    pub image_url: Option<String>,
    pub discord_username: Option<String>,
}

/// Observable session state. Delivered through `SessionListener`.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum SessionState {
    /// Initial value until `restore_session` has read secure storage. Show a
    /// neutral launch state, not sign-in.
    Unknown,
    SignedOut,
    SignedIn {
        account: Account,
    },
}

/// OAuth providers offered by the server.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum AuthProvider {
    Discord,
}

/// Everything native needs to run the web authentication session
/// (`ASWebAuthenticationSession` / Custom Tabs).
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct SignInRequest {
    /// Open this URL in the web auth session. It is the server's
    /// `/api/auth/expo-authorization-proxy` URL, which stores the OAuth state
    /// cookie in the browser before redirecting to the provider.
    pub authorize_url: String,
    /// The session completes when the browser navigates to `<scheme>://...`.
    /// Pass the full callback URL to `complete_sign_in`.
    pub callback_scheme: String,
}

/// Persisted under `secure_store::keys::SESSION` as JSON.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct StoredSession {
    pub version: u32,
    /// Better Auth cookies by name, merged from every `Set-Cookie` the
    /// server sends (same semantics as the Expo client's `getSetCookie`).
    pub cookies: BTreeMap<String, StoredCookie>,
    pub account: Account,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct StoredCookie {
    pub value: String,
    /// Unix milliseconds; `None` for session-lifetime cookies.
    pub expires_at_ms: Option<u64>,
}

impl StoredSession {
    pub(crate) const VERSION: u32 = 1;

    /// True while an unexpired Better Auth session token cookie exists
    /// (`better-auth.session_token` or its `__Secure-` variant).
    pub(crate) fn has_live_session_token(&self, now: SystemTime) -> bool {
        let now_ms = unix_ms(now);
        self.cookies.iter().any(|(name, cookie)| {
            is_session_token(name)
                && !cookie.value.is_empty()
                && cookie.expires_at_ms.is_none_or(|expires| expires > now_ms)
        })
    }

    /// Identifies the server session this record holds.
    pub(crate) fn key(&self) -> SessionKey {
        SessionKey {
            account_id: self.account.id.clone(),
            token: self
                .cookies
                .iter()
                .find(|(name, cookie)| is_session_token(name) && !cookie.value.is_empty())
                .map(|(_, cookie)| cookie.value.clone()),
        }
    }
}

fn is_session_token(cookie_name: &str) -> bool {
    cookie_name
        .trim_start_matches("__Secure-")
        .ends_with(".session_token")
}

/// One server session: the account plus its Better Auth session token value.
/// Session mutations compare keys so a late result from one session never
/// overwrites or deletes another (a sign-out, a new sign-in, a re-sign-in).
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct SessionKey {
    account_id: String,
    token: Option<String>,
}

/// What secure storage holds right now, as far as session mutations care.
#[derive(Debug, PartialEq, Eq)]
enum Current {
    Absent,
    Unreadable,
    Session(SessionKey),
}

impl Current {
    fn read(store: &dyn SecureStore) -> Result<Self, CoreError> {
        match read_stored(store) {
            Ok(None) => Ok(Self::Absent),
            Ok(Some(stored)) => Ok(Self::Session(stored.key())),
            Err(CoreError::Storage { .. }) => Ok(Self::Unreadable),
            Err(other) => Err(other),
        }
    }
}

/// Which stored record `store_session` may replace.
pub(crate) enum Replace {
    /// Whatever is stored: a completed sign-in wins over any earlier session.
    Any,
    /// Only this exact session (a refresh writing back what it read).
    Session(SessionKey),
}

/// The stored session an operation runs under. Captured once per operation so
/// account checks can compare against it after long-running work.
#[derive(Debug, Clone)]
pub(crate) struct ActiveSession {
    pub account: Account,
    /// `Cookie` header built from this account's jar only.
    pub cookie: String,
    /// The stored record this session was read from.
    pub key: SessionKey,
}

impl StoredSession {
    pub(crate) fn active(&self, now: SystemTime) -> ActiveSession {
        ActiveSession {
            account: self.account.clone(),
            cookie: crate::cookies::cookie_header(&self.cookies, unix_ms(now)),
            key: self.key(),
        }
    }
}

/// Reads and decodes the stored session. An unreadable record is reported
/// (`Storage`) and kept for diagnosis; `sign_out` clears it.
pub(crate) fn read_stored(store: &dyn SecureStore) -> Result<Option<StoredSession>, CoreError> {
    let Some(bytes) = store.get(keys::SESSION.into())? else {
        return Ok(None);
    };
    serde_json::from_slice(&bytes)
        .ok()
        .filter(|s: &StoredSession| s.version == StoredSession::VERSION)
        .map(Some)
        .ok_or_else(|| {
            CoreError::storage(
                "stored session decoding",
                "the saved session is unreadable. Sign out, then sign in again",
            )
        })
}

pub(crate) fn write_stored(
    store: &dyn SecureStore,
    session: &StoredSession,
) -> Result<(), CoreError> {
    let bytes = serde_json::to_vec(session)
        .map_err(|e| CoreError::storage("stored session encoding", e))?;
    Ok(store.set(keys::SESSION.into(), bytes)?)
}

impl WhispCore {
    /// Loads the stored session for one operation. `NotSignedIn` when absent;
    /// an expired session is deleted and `SignedOut` published.
    pub(crate) async fn active_session(&self) -> Result<ActiveSession, CoreError> {
        let store = Arc::clone(&self.secure_store);
        let stored = blocking(move || read_stored(&*store))
            .await?
            .ok_or(CoreError::NotSignedIn)?;
        let now = SystemTime::now();
        if stored.has_live_session_token(now) {
            return Ok(stored.active(now));
        }
        self.delete_session(Some(stored.key())).await?;
        Err(CoreError::NotSignedIn)
    }

    /// Persists `stored` if `replace` allows it and publishes `SignedIn`.
    /// Switching accounts first clears the previous account's in-memory state.
    /// Returns `false` (and changes nothing) when the stored record changed.
    pub(crate) async fn store_session(
        &self,
        stored: StoredSession,
        replace: Replace,
    ) -> Result<bool, CoreError> {
        let _write = self.session_write.lock().await;
        let account = stored.account.clone();
        let store = Arc::clone(&self.secure_store);
        let written = blocking(move || {
            if let Replace::Session(expected) = replace
                && Current::read(&*store)? != Current::Session(expected)
            {
                return Ok(false);
            }
            write_stored(&*store, &stored)?;
            Ok(true)
        })
        .await?;
        if written {
            if !matches!(self.session_state(), SessionState::SignedIn { account: ref current } if current.id == account.id)
            {
                self.reset_account_state();
            }
            self.session.publish(SessionState::SignedIn { account });
        }
        Ok(written)
    }

    /// Deletes the stored session and publishes `SignedOut`, but only while
    /// storage still holds `expected` (`None`: nothing readable). A record that
    /// is already gone, or unreadable, counts as cleared. Returns `false` (and
    /// changes nothing) when a different session was stored meanwhile.
    pub(crate) async fn delete_session(
        &self,
        expected: Option<SessionKey>,
    ) -> Result<bool, CoreError> {
        let _write = self.session_write.lock().await;
        let store = Arc::clone(&self.secure_store);
        let cleared = blocking(move || {
            match (Current::read(&*store)?, expected) {
                (Current::Absent, _) => return Ok(true),
                (Current::Unreadable, _) => (),
                (Current::Session(current), Some(expected)) if current == expected => (),
                (Current::Session(_), _) => return Ok(false),
            }
            store.delete(keys::SESSION.into())?;
            Ok(true)
        })
        .await?;
        if cleared {
            self.signed_out();
        }
        Ok(cleared)
    }

    /// Server rejected `session`: delete it if it is still the stored one,
    /// then publish `SignedOut`. `false` when a newer session replaced it.
    pub(crate) async fn expire_session(&self, session: &ActiveSession) -> Result<bool, CoreError> {
        self.delete_session(Some(session.key.clone())).await
    }

    /// Turns a server 401 into a cleared session (the `Unauthorized` contract).
    /// A 401 for a session that was already replaced is `AccountChanged`.
    pub(crate) async fn authorized<T>(
        &self,
        session: &ActiveSession,
        result: Result<T, CoreError>,
    ) -> Result<T, CoreError> {
        if matches!(result, Err(CoreError::Unauthorized)) && !self.expire_session(session).await? {
            return Err(CoreError::AccountChanged {
                operation: "the request".into(),
            });
        }
        result
    }

    /// Fails with `AccountChanged` unless `account_id` is still signed in.
    pub(crate) async fn ensure_account(
        &self,
        account_id: &str,
        operation: &str,
    ) -> Result<(), CoreError> {
        match self.active_session().await {
            Ok(current) if current.account.id == account_id => Ok(()),
            Ok(_) | Err(CoreError::NotSignedIn) => Err(CoreError::AccountChanged {
                operation: operation.into(),
            }),
            Err(other) => Err(other),
        }
    }

    pub(crate) fn signed_out(&self) {
        self.reset_account_state();
        self.session.publish(SessionState::SignedOut);
    }
}

pub(crate) fn unix_ms(time: SystemTime) -> u64 {
    time.duration_since(SystemTime::UNIX_EPOCH)
        .map(|d| u64::try_from(d.as_millis()).unwrap_or(u64::MAX))
        .unwrap_or(0)
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;
    use std::time::Duration;

    pub(crate) fn account() -> Account {
        Account {
            id: "user-1".into(),
            name: "augie".into(),
            image_url: None,
            discord_username: Some("augie".into()),
        }
    }

    pub(crate) fn session(cookie_name: &str, expires_at_ms: Option<u64>) -> StoredSession {
        StoredSession {
            version: StoredSession::VERSION,
            cookies: BTreeMap::from([(
                cookie_name.to_owned(),
                StoredCookie {
                    value: "token.signature".into(),
                    expires_at_ms,
                },
            )]),
            account: account(),
        }
    }

    #[test]
    fn session_token_liveness_respects_expiry_and_secure_prefix() {
        let now = SystemTime::UNIX_EPOCH + Duration::from_secs(1_000);
        assert!(session("better-auth.session_token", None).has_live_session_token(now));
        assert!(
            session("__Secure-better-auth.session_token", Some(1_000_001))
                .has_live_session_token(now)
        );
        assert!(!session("better-auth.session_token", Some(1_000_000)).has_live_session_token(now));
        assert!(!session("better-auth.state", None).has_live_session_token(now));
    }

    #[test]
    fn stored_session_round_trips_as_camel_case_json() {
        let stored = session("better-auth.session_token", Some(5));
        let json = serde_json::to_string(&stored).expect("encode");
        assert!(json.contains("\"expiresAtMs\":5"));
        assert!(json.contains("\"discordUsername\":\"augie\""));
        let decoded: StoredSession = serde_json::from_str(&json).expect("decode");
        assert_eq!(decoded, stored);
    }
}
