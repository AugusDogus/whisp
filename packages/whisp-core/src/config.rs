//! Process configuration supplied by the native app at construction time.
use crate::CoreError;
use std::path::{Path, PathBuf};

/// Which native shell hosts the core. Used for device naming and diagnostics.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum Platform {
    Ios,
    Android,
}

/// Whether the API base URL may use cleartext HTTP.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum TransportSecurity {
    /// Release builds: only `https://` base URLs are accepted.
    RequireHttps,
    /// Debug builds pointed at a local dev server (`http://10.0.2.2:3000`, a LAN IP).
    AllowCleartextForDevelopment,
}

/// Construction-time configuration. All values come from native build config;
/// nothing here is secret.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct CoreConfig {
    /// Server origin, e.g. `https://preview.example` or `http://10.0.2.2:3000`.
    /// Never hard-code production: inject per build configuration.
    pub api_base_url: String,
    /// Absolute, private, backup-excluded directory that survives app restarts
    /// (iOS: Application Support/whisp; Android: `filesDir/whisp`).
    pub app_data_dir: String,
    /// Absolute private cache directory for decrypted temp files and ciphertext
    /// downloads (iOS: Caches/whisp; Android: `cacheDir/whisp`).
    pub cache_dir: String,
    pub platform: Platform,
    /// Marketing version, e.g. `1.0.0 (42)`. Sent as diagnostics only.
    pub app_version: String,
    /// Human-readable device label shown in the account's device list.
    pub device_name: String,
    /// URL scheme registered for the OAuth callback (`whisp`, or a per-build
    /// variant such as `whisp-preview`). Must be a server-trusted origin.
    pub auth_callback_scheme: String,
    pub transport_security: TransportSecurity,
}

/// A `CoreConfig` that passed validation. Only constructed by `validate`.
#[derive(Debug, Clone)]
pub(crate) struct ValidatedConfig {
    pub api_base_url: String,
    pub app_data_dir: PathBuf,
    pub cache_dir: PathBuf,
    pub platform: Platform,
    pub app_version: String,
    pub app_build: Option<u32>,
    pub device_name: String,
    pub auth_callback_scheme: String,
    pub allow_cleartext: bool,
}

impl ValidatedConfig {
    pub(crate) fn validate(config: &CoreConfig) -> Result<Self, CoreError> {
        let url = reqwest::Url::parse(&config.api_base_url).map_err(|_| {
            CoreError::input(
                "api_base_url",
                "must be an absolute URL such as https://host",
            )
        })?;
        let scheme_allowed = matches!(
            (url.scheme(), config.transport_security),
            ("https", _) | ("http", TransportSecurity::AllowCleartextForDevelopment)
        );
        if !scheme_allowed {
            return Err(CoreError::input(
                "api_base_url",
                "must use https (http needs TransportSecurity::AllowCleartextForDevelopment)",
            ));
        }
        if url.host_str().is_none()
            || url.query().is_some()
            || url.fragment().is_some()
            || !url.username().is_empty()
        {
            return Err(CoreError::input(
                "api_base_url",
                "must be a bare origin without credentials, query, or fragment",
            ));
        }
        let app_data_dir = absolute(&config.app_data_dir, "app_data_dir")?;
        let cache_dir = absolute(&config.cache_dir, "cache_dir")?;
        if app_data_dir == cache_dir {
            return Err(CoreError::input(
                "cache_dir",
                "must differ from app_data_dir so cache eviction cannot delete send jobs",
            ));
        }
        if !valid_scheme(&config.auth_callback_scheme) {
            return Err(CoreError::input(
                "auth_callback_scheme",
                "must be a URL scheme such as `whisp` (letters, digits, + - .; starting with a letter)",
            ));
        }
        if config.device_name.trim().is_empty() {
            return Err(CoreError::input("device_name", "must not be empty"));
        }
        let app_version = config.app_version.trim().to_owned();
        let app_build = parse_app_build(&app_version);
        Ok(Self {
            api_base_url: url.origin().ascii_serialization(),
            app_data_dir,
            cache_dir,
            platform: config.platform,
            app_version,
            app_build,
            device_name: config.device_name.trim().to_owned(),
            auth_callback_scheme: config.auth_callback_scheme.clone(),
            allow_cleartext: config.transport_security
                == TransportSecurity::AllowCleartextForDevelopment,
        })
    }

    /// Plaintext opened for viewing. Swept by `purge_plaintext`.
    pub(crate) fn plaintext_dir(&self) -> PathBuf {
        self.cache_dir.join("whisp-plaintext")
    }

    /// Key-free upload completion receipts, writable while protected data is locked.
    pub(crate) fn transfer_receipt_dir(&self) -> PathBuf {
        self.app_data_dir.join("transfer-receipts")
    }

    /// Ciphertext that builds before streamed decryption downloaded for
    /// opening, possibly left by a crash. Swept by `purge_plaintext`.
    pub(crate) fn legacy_ciphertext_dir(&self) -> PathBuf {
        self.cache_dir.join("whisp-ciphertext")
    }

    /// Gate for `sign_in_with_dev_session`: development transport security and
    /// an API host on this machine or a private network (loopback, `localhost`,
    /// the Android emulator's `10.0.2.2`, RFC 1918, IPv6 unique local). Returns
    /// the Better Auth session cookie name the server uses for this origin:
    /// Better Auth prefixes `__Secure-` only when its base URL is https.
    pub(crate) fn dev_session_cookie_name(&self) -> Result<&'static str, CoreError> {
        if !self.allow_cleartext {
            return Err(CoreError::input(
                "transport_security",
                "development sign-in needs TransportSecurity::AllowCleartextForDevelopment",
            ));
        }
        let url = reqwest::Url::parse(&self.api_base_url).map_err(|_| dev_host_required())?;
        if !url.host_str().is_some_and(is_development_host) {
            return Err(dev_host_required());
        }
        Ok(if url.scheme() == "https" {
            "__Secure-better-auth.session_token"
        } else {
            "better-auth.session_token"
        })
    }

    /// `x-trpc-source` header value.
    pub(crate) fn trpc_source(&self) -> &'static str {
        match self.platform {
            Platform::Ios => "native-ios",
            Platform::Android => "native-android",
        }
    }
}

fn absolute(value: &str, field: &str) -> Result<PathBuf, CoreError> {
    let path = Path::new(value);
    if !path.is_absolute() {
        return Err(CoreError::input(
            field,
            "must be an absolute directory path",
        ));
    }
    Ok(path.to_path_buf())
}

fn dev_host_required() -> CoreError {
    CoreError::input(
        "api_base_url",
        "development sign-in needs a loopback, 10.0.2.2, or private network host",
    )
}

/// `host` as `Url::host_str` returns it (IPv6 in brackets, domains lowercased).
fn is_development_host(host: &str) -> bool {
    let ip = host
        .strip_prefix('[')
        .and_then(|inner| inner.strip_suffix(']'))
        .unwrap_or(host)
        .parse::<std::net::IpAddr>();
    match ip {
        Ok(std::net::IpAddr::V4(ip)) => ip.is_loopback() || ip.is_private(),
        Ok(std::net::IpAddr::V6(ip)) => ip.is_loopback() || ip.is_unique_local(),
        Err(_) => host == "localhost",
    }
}

/// Extracts the numeric build from `"0.4.29 (1038)"`.
fn parse_app_build(app_version: &str) -> Option<u32> {
    let inner = app_version.trim().strip_suffix(')')?;
    let (_, build) = inner.rsplit_once('(')?;
    build.trim().parse::<u32>().ok()
}

/// RFC 3986: ALPHA *( ALPHA / DIGIT / "+" / "-" / "." ).
fn valid_scheme(scheme: &str) -> bool {
    let mut chars = scheme.chars();
    chars.next().is_some_and(|c| c.is_ascii_alphabetic())
        && chars.all(|c| c.is_ascii_alphanumeric() || matches!(c, '+' | '-' | '.'))
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;

    pub(crate) fn config(root: &Path) -> CoreConfig {
        CoreConfig {
            api_base_url: "http://127.0.0.1:3000".into(),
            app_data_dir: root.join("data").to_string_lossy().into_owned(),
            cache_dir: root.join("cache").to_string_lossy().into_owned(),
            platform: Platform::Ios,
            app_version: "0.1.0 (1)".into(),
            device_name: "Test device".into(),
            auth_callback_scheme: "whisp".into(),
            transport_security: TransportSecurity::AllowCleartextForDevelopment,
        }
    }

    fn rejected_field(config: &CoreConfig) -> Option<String> {
        match ValidatedConfig::validate(config) {
            Err(CoreError::InvalidInput { field, .. }) => Some(field),
            _ => None,
        }
    }

    #[test]
    fn accepts_development_config() {
        let config = config(Path::new("/tmp/whisp-core"));
        let validated = ValidatedConfig::validate(&config).expect("valid config");
        assert_eq!(validated.app_data_dir, Path::new("/tmp/whisp-core/data"));
        assert_eq!(validated.api_base_url, "http://127.0.0.1:3000");
        assert!(validated.allow_cleartext);
        assert_eq!(
            validated.plaintext_dir(),
            Path::new("/tmp/whisp-core/cache/whisp-plaintext")
        );
    }

    #[test]
    fn release_builds_require_https() {
        let mut config = config(Path::new("/tmp/whisp-core"));
        config.transport_security = TransportSecurity::RequireHttps;
        assert_eq!(rejected_field(&config).as_deref(), Some("api_base_url"));
        config.api_base_url = "https://example.test".into();
        assert!(ValidatedConfig::validate(&config).is_ok());
    }

    #[test]
    fn rejects_invalid_fields() {
        let base = config(Path::new("/tmp/whisp-core"));
        type Mutation = fn(&mut CoreConfig);
        let cases: [(&str, Mutation); 7] = [
            ("api_base_url", |c| c.api_base_url = "not a url".into()),
            ("api_base_url", |c| c.api_base_url = "ftp://host".into()),
            ("api_base_url", |c| {
                c.api_base_url = "https://user:pw@host".into()
            }),
            ("app_data_dir", |c| c.app_data_dir = "relative/data".into()),
            ("cache_dir", |c| c.cache_dir = c.app_data_dir.clone()),
            ("auth_callback_scheme", |c| {
                c.auth_callback_scheme = "1whisp://".into()
            }),
            ("device_name", |c| c.device_name = "  ".into()),
        ];
        for (field, mutate) in cases {
            let mut config = base.clone();
            mutate(&mut config);
            assert_eq!(rejected_field(&config).as_deref(), Some(field));
        }
    }

    #[test]
    fn dev_sign_in_requires_development_mode_and_a_local_host() {
        let base = config(Path::new("/tmp/whisp-core"));
        let gate = |url: &str, transport: TransportSecurity| {
            let mut config = base.clone();
            config.api_base_url = url.into();
            config.transport_security = transport;
            ValidatedConfig::validate(&config)
                .expect("valid config")
                .dev_session_cookie_name()
        };
        let dev = TransportSecurity::AllowCleartextForDevelopment;
        for url in [
            "http://127.0.0.1:3000",
            "http://127.8.9.10",
            "http://localhost:3000",
            "http://LOCALHOST:3000",
            "http://[::1]:3000",
            "http://10.0.2.2:3000",
            "http://172.16.0.1",
            "http://172.31.255.254",
            "http://192.168.1.20:3000",
            "http://[fd12:3456::1]:3000",
        ] {
            assert_eq!(gate(url, dev), Ok("better-auth.session_token"), "{url}");
        }
        assert_eq!(
            gate("https://192.168.1.20", dev),
            Ok("__Secure-better-auth.session_token")
        );
        for url in [
            "https://whisp.chat",
            "http://example.test",
            "http://localhost.example.test",
            "http://8.8.8.8",
            "http://172.32.0.1",
            "http://169.254.1.1",
            "http://[2001:db8::1]",
        ] {
            assert!(
                matches!(gate(url, dev), Err(CoreError::InvalidInput { ref field, .. }) if field == "api_base_url"),
                "{url}"
            );
        }
        assert!(matches!(
            gate("https://192.168.1.20", TransportSecurity::RequireHttps),
            Err(CoreError::InvalidInput { ref field, .. }) if field == "transport_security"
        ));
    }

    #[test]
    fn scheme_validation_follows_rfc_3986() {
        assert!(valid_scheme("whisp"));
        assert!(valid_scheme("whisp-preview"));
        assert!(valid_scheme("chat.whisp+dev"));
        assert!(!valid_scheme(""));
        assert!(!valid_scheme("whisp://"));
        assert!(!valid_scheme("-whisp"));
    }
}
