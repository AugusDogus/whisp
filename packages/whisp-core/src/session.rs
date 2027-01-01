//! Account session: Better Auth cookie handoff mirrored from `@better-auth/expo`.
use crate::{CoreError, SecureStore, WhispCore, client::blocking, secure_store::keys};
use serde::{Deserialize, Serialize};
use std::{
    collections::BTreeMap,
    sync::{Arc, Mutex},
    time::SystemTime,
};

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
    /// Random, device-only key for the optional list snapshot. Lives and
    /// dies with this login, independently of MLS keys and queued sends.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub lists_key: Option<String>,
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

/// Matches Better Auth's `expiresIn: 400d, updateAge: 30d`: once a session
/// cookie has fewer than 370 days left, `get-session` slides it forward.
const SESSION_REFRESH_BEFORE_EXPIRY_MS: u64 = 370 * 86_400_000;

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

    /// True when the stored session cookie is old enough (30+ days) that
    /// Better Auth will roll its 400-day expiry forward on `get-session`.
    pub(crate) fn needs_refresh(&self, now: SystemTime) -> bool {
        let now_ms = unix_ms(now);
        let threshold = now_ms.saturating_add(SESSION_REFRESH_BEFORE_EXPIRY_MS);
        self.cookies.iter().any(|(name, cookie)| {
            is_session_token(name)
                && !cookie.value.is_empty()
                && cookie
                    .expires_at_ms
                    .is_some_and(|expires| expires > now_ms && expires <= threshold)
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

pub(crate) fn is_session_token(cookie_name: &str) -> bool {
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

/// Coalesces concurrent secure storage reads of the session: callers that
/// arrive while a read is in flight share its result instead of queueing
/// their own Keychain or Keystore call (several start at every launch). Only
/// in-flight reads are shared. The entry is dropped as soon as the read
/// completes, so no decrypted session outlives the operations that asked for
/// it, and every later operation reads protected storage again.
///
/// Every session mutation runs under `SessionWriteGuard`, which advances the
/// generation when it starts and ends. A caller joins a read only from the
/// current generation, so no caller arriving after a write began, or ended,
/// receives a result read before it.
///
/// The read runs on a blocking worker that publishes the result itself, so it
/// finishes even if every caller is cancelled, and waiters are woken from
/// that worker, never inline from another caller's poll (see `wake`).
#[derive(Default)]
pub(crate) struct SessionReads {
    state: Arc<Mutex<SessionReadState>>,
}

type ReadResult = Result<Option<StoredSession>, CoreError>;

#[derive(Default)]
struct SessionReadState {
    generation: u64,
    started: u64,
    inflight: Option<InflightRead>,
}

struct InflightRead {
    id: u64,
    generation: u64,
    result: tokio::sync::watch::Receiver<Option<ReadResult>>,
}

impl SessionReads {
    pub(crate) async fn read(&self, store: &Arc<dyn SecureStore>) -> ReadResult {
        let mut result = self.join_or_start(store)?;
        let read = result
            .wait_for(Option::is_some)
            .await
            .map(|shared| shared.clone())
            .ok()
            .flatten();
        read.unwrap_or_else(|| {
            Err(CoreError::storage(
                "stored session read",
                "the secure storage worker stopped without a result; retry the operation",
            ))
        })
    }

    fn join_or_start(
        &self,
        store: &Arc<dyn SecureStore>,
    ) -> Result<tokio::sync::watch::Receiver<Option<ReadResult>>, CoreError> {
        let mut state = self.state.lock().map_err(|_| poisoned())?;
        // A closed channel without a result means the worker panicked.
        if let Some(read) = &state.inflight
            && read.generation == state.generation
            && read.result.has_changed().is_ok()
        {
            return Ok(read.result.clone());
        }
        state.started += 1;
        let id = state.started;
        let (publish, result) = tokio::sync::watch::channel(None);
        state.inflight = Some(InflightRead {
            id,
            generation: state.generation,
            result: result.clone(),
        });
        drop(state);
        let registry = Arc::clone(&self.state);
        let store = Arc::clone(store);
        drop(tokio::task::spawn_blocking(move || {
            let read = read_stored(&*store);
            // Unregister first: a caller arriving now starts a fresh read.
            if let Ok(mut state) = registry.lock()
                && state.inflight.as_ref().is_some_and(|read| read.id == id)
            {
                state.inflight = None;
            }
            publish.send_replace(Some(read));
        }));
        Ok(result)
    }

    #[cfg(test)]
    pub(crate) fn has_inflight(&self) -> bool {
        self.state
            .lock()
            .is_ok_and(|state| state.inflight.is_some())
    }

    /// Ends sharing of reads that started before now.
    fn advance(&self) {
        if let Ok(mut state) = self.state.lock() {
            state.generation += 1;
            state.inflight = None;
        }
    }
}

fn poisoned() -> CoreError {
    CoreError::storage(
        "stored session read",
        "the session read registry is poisoned",
    )
}

/// Held by every mutation of the stored session (`session_write`). Advances
/// the read generation on acquisition and release.
pub(crate) struct SessionWriteGuard<'a> {
    _write: tokio::sync::MutexGuard<'a, ()>,
    reads: &'a SessionReads,
}

impl Drop for SessionWriteGuard<'_> {
    fn drop(&mut self) {
        self.reads.advance();
    }
}

impl WhispCore {
    /// Serializes a session mutation; see `SessionReads`.
    pub(crate) async fn session_write(&self) -> SessionWriteGuard<'_> {
        let write = self.session_write.lock().await;
        self.session_reads.advance();
        SessionWriteGuard {
            _write: write,
            reads: &self.session_reads,
        }
    }

    /// Loads the stored session for one operation. `NotSignedIn` when absent;
    /// an expired session is deleted and `SignedOut` published.
    pub(crate) async fn active_session(&self) -> Result<ActiveSession, CoreError> {
        Ok(self.active_stored().await?.active(SystemTime::now()))
    }

    /// `active_session`'s record itself, for an operation that writes it back.
    pub(crate) async fn active_stored(&self) -> Result<StoredSession, CoreError> {
        let stored = self
            .session_reads
            .read(&self.secure_store)
            .await?
            .ok_or(CoreError::NotSignedIn)?;
        if stored.has_live_session_token(SystemTime::now()) {
            return Ok(stored);
        }
        self.delete_session(Some(stored.key())).await?;
        Err(CoreError::NotSignedIn)
    }

    /// Runs a session transition on the runtime and waits for it. The
    /// transition finishes even if the caller is cancelled, so secure storage
    /// never changes without the matching account reset, plaintext cleanup,
    /// lists cache key and session publication (a cancelled caller could
    /// otherwise stop between a blocking storage write and those steps).
    pub(crate) async fn to_completion<T, F>(
        &self,
        operation: &'static str,
        transition: impl FnOnce(Arc<Self>) -> F,
    ) -> Result<T, CoreError>
    where
        T: Send + 'static,
        F: std::future::Future<Output = Result<T, CoreError>> + Send + 'static,
    {
        let core = self.this.upgrade().ok_or_else(|| {
            CoreError::storage(
                operation,
                "whisp core was released during the session change",
            )
        })?;
        tokio::spawn(transition(core))
            .await
            .map_err(|e| CoreError::storage(operation, e))?
    }

    /// Persists `stored` if `replace` allows it and publishes `SignedIn`.
    /// Switching accounts first clears the previous account's in-memory state.
    /// Returns `false` (and changes nothing) when the stored record changed.
    /// Completes even if the caller is cancelled (`to_completion`).
    pub(crate) async fn store_session(
        &self,
        stored: StoredSession,
        replace: Replace,
    ) -> Result<bool, CoreError> {
        self.to_completion("stored session update", |core| async move {
            core.store_session_now(stored, replace).await
        })
        .await
    }

    async fn store_session_now(
        &self,
        stored: StoredSession,
        replace: Replace,
    ) -> Result<bool, CoreError> {
        let _write = self.session_write().await;
        let account = stored.account.clone();
        let lists_key = stored.lists_key.clone();
        let fresh_login = matches!(replace, Replace::Any);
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
            if fresh_login {
                self.replace_lists_cache(lists_key).await;
            }
            self.session.publish(SessionState::SignedIn { account });
        }
        Ok(written)
    }

    /// Deletes the stored session and publishes `SignedOut`, but only while
    /// storage still holds `expected` (`None`: nothing readable). A record that
    /// is already gone, or unreadable, counts as cleared. Returns `false` (and
    /// changes nothing) when a different session was stored meanwhile.
    /// Completes even if the caller is cancelled (`to_completion`).
    pub(crate) async fn delete_session(
        &self,
        expected: Option<SessionKey>,
    ) -> Result<bool, CoreError> {
        self.to_completion("stored session removal", |core| async move {
            core.delete_session_now(expected).await
        })
        .await
    }

    async fn delete_session_now(&self, expected: Option<SessionKey>) -> Result<bool, CoreError> {
        let _write = self.session_write().await;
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
            self.replace_lists_cache(None).await;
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
            lists_key: None,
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

    #[test]
    fn session_refresh_triggers_once_30_days_have_elapsed() {
        let now = SystemTime::UNIX_EPOCH + Duration::from_secs(10_000);
        let now_ms = unix_ms(now);
        let day = 86_400_000_u64;
        assert!(!session("better-auth.session_token", None).needs_refresh(now));
        assert!(!session("better-auth.session_token", Some(now_ms + 399 * day)).needs_refresh(now));
        assert!(
            session(
                "__Secure-better-auth.session_token",
                Some(now_ms + 370 * day)
            )
            .needs_refresh(now)
        );
        assert!(!session("better-auth.session_token", Some(now_ms)).needs_refresh(now));
    }
}
