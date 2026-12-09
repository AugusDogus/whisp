//! Discord profiles (`auth.discordProfile`, `auth.refreshAvatar`), with the behavior
//! of the removed Expo app (`apps/expo/src/hooks/useDiscordProfile.ts` and
//! `components/discord-profile-card.tsx` in git history).
use crate::{CoreError, WhispCore, friends::require_id, session::Replace};
use serde::Deserialize;
use serde_json::json;
use std::{sync::Arc, time::SystemTime};

/// A whisp user's Discord profile as saved by the server.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct DiscordProfile {
    pub name: String,
    /// Discord username (unique handle).
    pub username: Option<String>,
    pub avatar_url: Option<String>,
    /// `None` until the server first synced cosmetics from Discord.
    pub cosmetics: Option<DiscordCosmetics>,
    /// The saved cosmetics are older than a day (or missing). Call
    /// `refresh_discord_profile(user_id, IfStale)` once per screen visit; keep
    /// showing the saved profile meanwhile and on failure.
    pub needs_refresh: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct DiscordCosmetics {
    pub banner_url: Option<String>,
    /// Profile accent color as `0xRRGGBB`.
    pub accent_color: Option<u32>,
    pub avatar_decoration_url: Option<String>,
    pub guild_tag: Option<GuildTag>,
    pub nameplate_url: Option<String>,
    /// Public Discord badge labels (for example "Active Developer").
    pub badges: Vec<String>,
    pub last_synced_at: SystemTime,
}

/// The server tag shown next to the name.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct GuildTag {
    pub tag: String,
    pub badge_url: Option<String>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum ProfileRefresh {
    /// Always fetch from Discord (pull to refresh, "refresh avatar").
    Force,
    /// Only when the saved profile is older than a day.
    IfStale,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct ProfileEnvelope {
    profile: ProfileRow,
    needs_refresh: bool,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct ProfileRow {
    name: String,
    username: Option<String>,
    avatar_url: Option<String>,
    cosmetics: Option<CosmeticsRow>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct CosmeticsRow {
    banner_url: Option<String>,
    accent_color: Option<String>,
    decoration_url: Option<String>,
    guild_tag: Option<GuildTagRow>,
    nameplate_url: Option<String>,
    #[serde(default)]
    badges: Vec<String>,
    last_synced_at: i64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct GuildTagRow {
    tag: String,
    badge_url: Option<String>,
}

/// `auth.refreshAvatar`: `{success: true, profile, needsRefresh}` or
/// `{success: false, code, error}` (HTTP 200 either way).
#[derive(Deserialize)]
#[serde(untagged)]
enum RefreshResult {
    Refreshed(Box<ProfileEnvelope>),
    Rejected { code: String, error: String },
}

impl From<ProfileEnvelope> for DiscordProfile {
    fn from(envelope: ProfileEnvelope) -> Self {
        let row = envelope.profile;
        Self {
            name: row.name,
            username: row.username,
            avatar_url: row.avatar_url,
            cosmetics: row.cosmetics.map(|c| DiscordCosmetics {
                banner_url: c.banner_url.map(|url| animated_banner(&url)),
                accent_color: c.accent_color.as_deref().and_then(parse_color),
                avatar_decoration_url: c.decoration_url,
                guild_tag: c.guild_tag.map(|tag| GuildTag {
                    tag: tag.tag,
                    badge_url: tag.badge_url,
                }),
                nameplate_url: c.nameplate_url,
                badges: c.badges,
                last_synced_at: crate::timestamp::system_time(c.last_synced_at),
            }),
            needs_refresh: envelope.needs_refresh,
        }
    }
}

/// Discord serves an animated banner (`a_` hash) as a GIF of several megabytes.
/// Ask for animated WebP instead: a fraction of the size, still animated, and
/// decoded by both platforms. Anything else passes through.
pub(crate) fn animated_banner(url: &str) -> String {
    let Ok(mut parsed) = reqwest::Url::parse(url) else {
        return url.to_owned();
    };
    let is_animated_banner = parsed.host_str() == Some("cdn.discordapp.com")
        && parsed.path().starts_with("/banners/")
        && parsed
            .path_segments()
            .and_then(|mut segments| segments.next_back())
            .is_some_and(|file| file.starts_with("a_") && file.ends_with(".gif"));
    if !is_animated_banner {
        return url.to_owned();
    }
    let path = format!("{}.webp", parsed.path().trim_end_matches(".gif"));
    parsed.set_path(&path);
    let size = parsed
        .query_pairs()
        .find(|(key, _)| key == "size")
        .map(|(_, value)| value.into_owned())
        .unwrap_or_else(|| "1024".to_owned());
    parsed
        .query_pairs_mut()
        .clear()
        .append_pair("size", &size)
        .append_pair("animated", "true");
    parsed.into()
}

#[uniffi::export(async_runtime = "tokio")]
impl WhispCore {
    /// The saved Discord profile of yourself or a friend. `Server(403)` for
    /// anyone else; `Server(404)` when the user no longer exists.
    pub async fn discord_profile(&self, user_id: String) -> Result<DiscordProfile, CoreError> {
        require_id("user_id", &user_id)?;
        let session = self.active_session().await?;
        let result = self
            .api
            .query::<ProfileEnvelope>(
                &session.cookie,
                "auth.discordProfile",
                Some(json!({"userId": user_id})),
            )
            .await;
        Ok(self.authorized(&session, result).await?.into())
    }

    /// Fetches the profile from Discord and saves it on the server (avatar and
    /// cosmetics together). For your own profile the signed-in `Account` is
    /// updated and `SignedIn` republished when the name or avatar changed.
    /// On failure the saved profile is unchanged: `Server(502)` when Discord
    /// is unreachable, `Server(403/404)` as for `discord_profile`.
    pub async fn refresh_discord_profile(
        &self,
        user_id: String,
        mode: ProfileRefresh,
    ) -> Result<DiscordProfile, CoreError> {
        require_id("user_id", &user_id)?;
        let session = self.active_session().await?;
        let mode_text = match mode {
            ProfileRefresh::Force => "force",
            ProfileRefresh::IfStale => "if-stale",
        };
        let result = self
            .api
            .mutate::<RefreshResult>(
                &session.cookie,
                "auth.refreshAvatar",
                json!({"userId": user_id, "mode": mode_text}),
            )
            .await;
        let profile: DiscordProfile = match self.authorized(&session, result).await? {
            RefreshResult::Refreshed(envelope) => (*envelope).into(),
            RefreshResult::Rejected { code, error } => {
                return Err(CoreError::Server {
                    operation: "auth.refreshAvatar".into(),
                    status: match code.as_str() {
                        "FORBIDDEN" => 403,
                        "NOT_FOUND" => 404,
                        _ => 502,
                    },
                    reason: error,
                    failure: None,
                });
            }
        };
        if user_id == session.account.id {
            self.update_cached_account(&session, &profile).await?;
        }
        Ok(profile)
    }
}

impl WhispCore {
    /// Writes the refreshed name/avatar into the stored session, only while
    /// that exact session is still stored (a newer sign-in or sign-out wins).
    async fn update_cached_account(
        &self,
        session: &crate::session::ActiveSession,
        profile: &DiscordProfile,
    ) -> Result<(), CoreError> {
        let store = Arc::clone(&self.secure_store);
        let Some(mut stored) =
            crate::client::blocking(move || crate::session::read_stored(&*store)).await?
        else {
            return Ok(());
        };
        if stored.key() != session.key {
            return Ok(());
        }
        let mut account = stored.account.clone();
        account.name.clone_from(&profile.name);
        account.image_url.clone_from(&profile.avatar_url);
        if profile.username.is_some() {
            account.discord_username.clone_from(&profile.username);
        }
        if account == stored.account {
            return Ok(());
        }
        stored.account = account;
        self.store_session(stored, Replace::Session(session.key.clone()))
            .await
            .map(drop)
    }
}

/// `#rrggbb` to `0xRRGGBB`.
fn parse_color(text: &str) -> Option<u32> {
    let hex = text.strip_prefix('#')?;
    if hex.len() != 6 || !hex.chars().all(|c| c.is_ascii_hexdigit()) {
        return None;
    }
    u32::from_str_radix(hex, 16).ok()
}

#[cfg(test)]
#[path = "profile_tests.rs"]
mod tests;
