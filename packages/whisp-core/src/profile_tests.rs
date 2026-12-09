use super::*;
use crate::{
    SessionState,
    secure_store::tests::MemoryStore,
    session::read_stored,
    test_server::{MockServer, Response, core_at, sign_in},
};
use serde_json::Value;

fn profile(avatar: &str) -> Value {
    json!({
        "name": "augie",
        "username": "augie",
        "avatarUrl": avatar,
        "cosmetics": {
            "bannerUrl": "https://cdn/banner.png",
            "accentColor": "#5865f2",
            "decorationUrl": null,
            "guildTag": {"tag": "WSP", "badgeUrl": "https://cdn/badge.png"},
            "nameplateUrl": null,
            "badges": ["Active Developer"],
            "lastSyncedAt": 1_700_000_000_000_i64
        }
    })
}

fn server() -> MockServer {
    MockServer::start(|request| match request.path.as_str() {
        "/api/trpc/auth.discordProfile" => match request.input()["userId"].as_str() {
            Some("stranger") => Response::trpc_error(
                403,
                "You can only view Discord details for yourself and your friends.",
            ),
            _ => Response::trpc(
                json!({"profile": {"name": "bea", "username": null, "avatarUrl": null, "cosmetics": null},
                       "needsRefresh": true}),
                None,
            ),
        },
        "/api/trpc/auth.refreshAvatar" => match request.input()["userId"].as_str() {
            Some("u2") => Response::trpc(
                json!({"success": false, "code": "BAD_GATEWAY",
                       "error": "Discord profile details could not be loaded. Your whisp profile is unchanged. Try again shortly."}),
                None,
            ),
            _ => Response::trpc(
                json!({"success": true, "needsRefresh": false,
                       "profile": profile("https://cdn/new.png"), "image": "https://cdn/new.png"}),
                None,
            ),
        },
        _ => Response::json(404, &Value::Null),
    })
}

#[tokio::test]
async fn discord_profile_maps_saved_profiles_and_permission_errors() {
    let server = server();
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    sign_in(&store);
    let core = core_at(&server, root.path(), &store);
    assert_eq!(
        core.discord_profile("u2".into()).await,
        Ok(DiscordProfile {
            name: "bea".into(),
            username: None,
            avatar_url: None,
            cosmetics: None,
            needs_refresh: true,
        })
    );
    assert!(matches!(
        core.discord_profile("stranger".into()).await,
        Err(CoreError::Server { status: 403, reason, .. }) if reason.starts_with("You can only view")
    ));
}

#[tokio::test]
async fn refreshing_your_own_profile_updates_the_signed_in_account() {
    let server = server();
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    sign_in(&store);
    let core = core_at(&server, root.path(), &store);
    core.restore_session().await.expect("restore");
    let refreshed = core
        .refresh_discord_profile("user-1".into(), ProfileRefresh::IfStale)
        .await
        .expect("refresh");
    assert_eq!(
        refreshed.cosmetics,
        Some(DiscordCosmetics {
            banner_url: Some("https://cdn/banner.png".into()),
            accent_color: Some(0x5865f2),
            avatar_decoration_url: None,
            guild_tag: Some(GuildTag {
                tag: "WSP".into(),
                badge_url: Some("https://cdn/badge.png".into())
            }),
            nameplate_url: None,
            badges: vec!["Active Developer".into()],
            last_synced_at: crate::timestamp::system_time(1_700_000_000_000),
        })
    );
    assert_eq!(
        server.requests()[0].input(),
        json!({"userId": "user-1", "mode": "if-stale"})
    );
    let SessionState::SignedIn { account } = core.session_state() else {
        panic!("still signed in");
    };
    assert_eq!(account.image_url.as_deref(), Some("https://cdn/new.png"));
    let stored = read_stored(&store).expect("read").expect("stored");
    assert_eq!(stored.account, account);
}

#[tokio::test]
async fn refresh_rejections_keep_the_saved_profile() {
    let server = server();
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    sign_in(&store);
    let core = core_at(&server, root.path(), &store);
    assert!(matches!(
        core.refresh_discord_profile("u2".into(), ProfileRefresh::Force).await,
        Err(CoreError::Server { operation, status: 502, reason, .. })
            if operation == "auth.refreshAvatar" && reason.contains("unchanged")
    ));
}

#[test]
fn accent_colors_parse_only_six_digit_hex() {
    assert_eq!(parse_color("#00ff7f"), Some(0x00ff7f));
    assert_eq!(parse_color("00ff7f"), None);
    assert_eq!(parse_color("#fff"), None);
    assert_eq!(parse_color("#gggggg"), None);
}

#[test]
fn animated_banners_ask_for_animated_webp_and_others_pass_through() {
    assert_eq!(
        super::animated_banner(
            "https://cdn.discordapp.com/banners/1/a_0123456789abcdef0123456789abcdef.gif?size=1024"
        ),
        "https://cdn.discordapp.com/banners/1/a_0123456789abcdef0123456789abcdef.webp?size=1024&animated=true"
    );
    let still =
        "https://cdn.discordapp.com/banners/1/0123456789abcdef0123456789abcdef.webp?size=1024";
    assert_eq!(super::animated_banner(still), still);
    let elsewhere = "https://example.com/banners/1/a_0123456789abcdef0123456789abcdef.gif";
    assert_eq!(super::animated_banner(elsewhere), elsewhere);
}
