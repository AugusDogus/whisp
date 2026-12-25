//! Better Auth Discord sign-in, mirroring `@better-auth/expo` 1.6's client as
//! the removed Expo app used it (`apps/expo/src/utils/auth.ts` in git history)
//! and the server's Expo authorization proxy
//! (`packages/auth/src/expo-oauth-proxy.ts`):
//!
//! 1. `POST /api/auth/sign-in/social` returns the provider URL and may set the
//!    OAuth state cookie, which stays in memory until the callback.
//! 2. The browser opens `/api/auth/expo-authorization-proxy?authorizationURL=...
//!    [&oauthState=...]`, which plants the state cookie and redirects to Discord.
//!    A preview answers `browserHandoff: false` instead: its OAuth proxy keeps
//!    the state in the provider URL, so the browser opens Discord directly.
//! 3. The server redirects to `<scheme>://...?cookie=<Set-Cookie>`; the cookie
//!    is merged into the jar and validated with `/api/auth/get-session`.
use crate::{
    Account, AuthProvider, CoreError, SignInRequest, WhispCore,
    api::AuthResponse,
    client::blocking,
    cookies::{self, CookieJar},
    session::{Replace, StoredSession, read_stored, unix_ms},
};
use serde::Deserialize;
use serde_json::{Value, json};
use std::{
    sync::Arc,
    time::{Duration, Instant, SystemTime},
};

/// How long a `begin_sign_in` stays completable. Matches the OAuth state
/// cookie's lifetime on the server (`Max-Age=600`).
pub(crate) const PENDING_SIGN_IN_TTL: Duration = Duration::from_secs(600);

/// The in-memory half of a sign-in started by `begin_sign_in`. Only a callback
/// arriving while one is pending can complete a sign-in, so a forwarded deep
/// link cannot plant a session (login CSRF / session fixation).
pub(crate) struct PendingSignIn {
    /// OAuth state cookies from `sign-in/social`.
    pub jar: CookieJar,
    /// Exact redirect for this browser attempt, before Better Auth adds cookies.
    callback: String,
    pub started_at: Instant,
}

/// Path of the callback deep link. Better Auth accepts any path under a
/// trusted custom scheme (`whisp://`, `whisp-preview://`).
const CALLBACK_PATH: &str = "auth/callback";

#[derive(Deserialize)]
struct SessionUser {
    id: String,
    name: String,
    image: Option<String>,
    #[serde(rename = "discordUsername")]
    discord_username: Option<String>,
}

#[derive(Deserialize)]
struct SessionPayload {
    user: SessionUser,
}

impl WhispCore {
    pub(crate) async fn begin_sign_in_impl(
        &self,
        provider: AuthProvider,
    ) -> Result<SignInRequest, CoreError> {
        let provider = match provider {
            AuthProvider::Discord => "discord",
        };
        let scheme = &self.config.auth_callback_scheme;
        let callback = format!(
            "{}://{CALLBACK_PATH}/{}",
            scheme.to_ascii_lowercase(),
            uuid::Uuid::new_v4()
        );
        let response = self
            .api
            .auth_post(
                "",
                "sign-in/social",
                json!({"provider": provider, "callbackURL": callback}),
            )
            .await?;
        let provider_url = provider_url(&response.body)?;
        let mut jar = CookieJar::new();
        merge_auth_cookies(&mut jar, &response);
        let authorize_url = if response.body.get("browserHandoff") == Some(&Value::Bool(false)) {
            provider_url
        } else {
            authorize_url(self.api.base_url(), &provider_url, &jar)?
        };
        *self.pending_sign_in.lock().map_err(|_| poisoned())? = Some(PendingSignIn {
            callback,
            jar,
            started_at: Instant::now(),
        });
        Ok(SignInRequest {
            authorize_url,
            callback_scheme: scheme.clone(),
        })
    }

    pub(crate) async fn complete_sign_in_impl(
        &self,
        callback_url: String,
    ) -> Result<Account, CoreError> {
        let url = reqwest::Url::parse(&callback_url)
            .map_err(|_| failed("the sign-in callback URL is malformed"))?;
        // A late redirect from a cancelled browser must not consume the new attempt.
        let pending = {
            let mut slot = self.pending_sign_in.lock().map_err(|_| poisoned())?;
            if let Some(active) = slot.as_ref()
                && url.as_str().split(['?', '#']).next() != Some(active.callback.as_str())
            {
                return Err(failed(
                    "this link belongs to another sign-in. Finish the current sign-in",
                ));
            }
            slot.take()
                .ok_or_else(|| failed("no sign-in is in progress. Start signing in again"))?
        };
        if pending.started_at.elapsed() > PENDING_SIGN_IN_TTL {
            return Err(failed("the sign-in took too long. Start signing in again"));
        }
        let mut jar = pending.jar;
        let cookie = callback_cookie(&url)?;
        let now = SystemTime::now();
        cookies::merge_set_cookie(&mut jar, &cookie, unix_ms(now));
        self.finish_sign_in(jar, now, "the server did not accept the new session")
            .await
    }

    /// Development-only sign-in with an existing Better Auth session cookie
    /// value. Gated by `ValidatedConfig::dev_session_cookie_name`; the cookie
    /// then takes the same path as an OAuth callback's.
    pub(crate) async fn sign_in_with_dev_session_impl(
        &self,
        session_token: String,
    ) -> Result<Account, CoreError> {
        let cookie_name = self.config.dev_session_cookie_name()?;
        if session_token.is_empty()
            || !session_token
                .chars()
                .all(|c| c.is_ascii_graphic() && !matches!(c, ';' | ',' | '"' | '\\'))
        {
            return Err(CoreError::input(
                "session_token",
                "must be the signed Better Auth session cookie value (`<token>.<signature>`, no spaces, `;`, `,`, quotes, or backslashes)",
            ));
        }
        let now = SystemTime::now();
        let mut jar = CookieJar::new();
        cookies::merge_set_cookie(
            &mut jar,
            &format!("{cookie_name}={session_token}; Path=/; HttpOnly; SameSite=Lax"),
            unix_ms(now),
        );
        self.finish_sign_in(
            jar,
            now,
            "the server did not accept the development session token",
        )
        .await
    }

    /// Validates `jar`'s session with `get-session`, persists it (replacing any
    /// stored session), and publishes `SignedIn`. Stores nothing on failure.
    async fn finish_sign_in(
        &self,
        jar: CookieJar,
        now: SystemTime,
        rejected: &str,
    ) -> Result<Account, CoreError> {
        let mut stored = StoredSession {
            version: StoredSession::VERSION,
            lists_key: Some(whisp_mls::generate_storage_key()),
            cookies: jar,
            account: Account {
                id: String::new(),
                name: String::new(),
                image_url: None,
                discord_username: None,
            },
        };
        if !stored.has_live_session_token(now) {
            return Err(failed("the server did not return a session"));
        }
        let account = match self.fetch_account(&mut stored.cookies).await {
            Ok(Some(account)) => account,
            Ok(None) | Err(CoreError::Unauthorized) => return Err(failed(rejected)),
            Err(other) => return Err(other),
        };
        stored.account = account.clone();
        // Before `SignedIn` is published: the apps then resume sends that are
        // not blocked. A send that cannot be released keeps its manual retry,
        // so a journal problem never prevents signing in.
        let _released = self.release_signed_out_sends(&stored.active(now)).await;
        self.store_session(stored, Replace::Any).await?;
        Ok(account)
    }

    pub(crate) async fn current_account_impl(&self) -> Result<Account, CoreError> {
        // One (coalesced) read: the write-back below replaces only this record.
        let mut stored = self.active_stored().await?;
        let session = stored.active(SystemTime::now());
        let changed = || CoreError::AccountChanged {
            operation: "account refresh".into(),
        };
        let fetched = self.fetch_account(&mut stored.cookies).await;
        let account = match self.authorized(&session, fetched).await? {
            Some(account) if account.id == session.account.id => account,
            Some(_) => return Err(changed()),
            None => {
                // Better Auth answers `null` for an unknown or revoked session.
                return Err(if self.expire_session(&session).await? {
                    CoreError::Unauthorized
                } else {
                    changed()
                });
            }
        };
        stored.account = account.clone();
        // A sign-out or another sign-in during the fetch wins over this refresh.
        if !self
            .store_session(stored, Replace::Session(session.key))
            .await?
        {
            return Err(changed());
        }
        Ok(account)
    }

    /// Clears the stored session and publishes `SignedOut`, then revokes the
    /// server session (best effort: sign-out must work offline). Runs to
    /// completion even if the caller is cancelled, and the device is signed
    /// out before any network, so a slow or unreachable server never delays it
    /// and a cancelled caller never leaves a revoked session signed in. A
    /// session completed meanwhile is kept: it has its own token.
    pub(crate) async fn sign_out_impl(&self) -> Result<(), CoreError> {
        self.to_completion("sign out", |core| async move { core.sign_out_now().await })
            .await
    }

    async fn sign_out_now(&self) -> Result<(), CoreError> {
        let store = Arc::clone(&self.secure_store);
        let stored = blocking(move || match read_stored(&*store) {
            Ok(stored) => Ok(stored),
            // An unreadable record is deleted below; nothing to revoke.
            Err(CoreError::Storage { .. }) => Ok(None),
            Err(other) => Err(other),
        })
        .await?;
        let expected = stored.as_ref().map(StoredSession::key);
        // A failed local delete keeps the server session too, so the device is
        // never left signed in with a revoked one; the caller can retry.
        self.delete_session(expected).await?;
        if let Some(stored) = stored {
            let cookie = stored.active(SystemTime::now()).cookie;
            // The local sign-out above is what the user asked for; a server that
            // cannot be reached keeps the session only until it expires.
            let _revoked = self.api.auth_post(&cookie, "sign-out", json!({})).await;
        }
        Ok(())
    }

    /// `GET /api/auth/get-session` with `jar`; merges refreshed cookies into it.
    async fn fetch_account(&self, jar: &mut CookieJar) -> Result<Option<Account>, CoreError> {
        let now = unix_ms(SystemTime::now());
        let response = self
            .api
            .auth_get(&cookies::cookie_header(jar, now), "get-session")
            .await?;
        merge_auth_cookies(jar, &response);
        account(response.body)
    }
}

fn merge_auth_cookies(jar: &mut CookieJar, response: &AuthResponse) {
    if let Some(set_cookie) = &response.set_cookie
        && cookies::has_better_auth_cookies(set_cookie)
    {
        cookies::merge_set_cookie(jar, set_cookie, unix_ms(SystemTime::now()));
    }
}

fn provider_url(body: &Value) -> Result<String, CoreError> {
    let url = body
        .get("url")
        .and_then(Value::as_str)
        .ok_or_else(|| failed("the server did not return a sign-in URL"))?;
    let parsed = reqwest::Url::parse(url).map_err(|_| failed("the sign-in URL is invalid"))?;
    if parsed.scheme() != "https" {
        return Err(failed("the sign-in URL does not use https"));
    }
    Ok(url.to_owned())
}

fn authorize_url(base_url: &str, provider_url: &str, jar: &CookieJar) -> Result<String, CoreError> {
    let mut url = reqwest::Url::parse(&format!("{base_url}/api/auth/expo-authorization-proxy"))
        .map_err(|_| failed("the server URL is invalid"))?;
    {
        let mut query = url.query_pairs_mut();
        query.append_pair("authorizationURL", provider_url);
        if let Some(state) = cookies::oauth_state(jar) {
            query.append_pair("oauthState", state);
        }
    }
    Ok(url.into())
}

/// Extracts the `cookie` parameter from `<scheme>://...?cookie=...`.
fn callback_cookie(url: &reqwest::Url) -> Result<String, CoreError> {
    let mut cookie = None;
    for (key, value) in url.query_pairs() {
        match key.as_ref() {
            "error" => {
                return Err(failed("the sign-in provider returned an error"));
            }
            "cookie" if !value.is_empty() => cookie = Some(value.into_owned()),
            _ => (),
        }
    }
    cookie.ok_or_else(|| failed("the sign-in callback did not include a session"))
}

fn account(body: Value) -> Result<Option<Account>, CoreError> {
    if body.is_null() {
        return Ok(None);
    }
    let payload: SessionPayload =
        serde_json::from_value(body).map_err(|_| CoreError::ProtocolFailure {
            operation: "auth/get-session".into(),
            reason: "the session response was not in the expected format".into(),
        })?;
    Ok(Some(Account {
        id: payload.user.id,
        name: payload.user.name,
        image_url: payload.user.image,
        discord_username: payload.user.discord_username,
    }))
}

fn failed(reason: &str) -> CoreError {
    CoreError::SignInFailed {
        reason: reason.into(),
    }
}

fn poisoned() -> CoreError {
    CoreError::storage("sign-in state", "the pending sign-in state is poisoned")
}

#[cfg(test)]
#[path = "auth_tests.rs"]
mod tests;
