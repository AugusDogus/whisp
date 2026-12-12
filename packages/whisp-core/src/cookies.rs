//! Better Auth cookie jar, ported from `@better-auth/expo` 1.6 (`getSetCookie`,
//! `getCookie`, `hasBetterAuthCookies`) and `better-auth/cookies`
//! (`splitSetCookieHeader`, `parseSetCookieHeader`). Each account's jar is
//! stored with its session; nothing is shared between accounts.
use crate::{session::StoredCookie, timestamp};
use std::collections::BTreeMap;

pub(crate) type CookieJar = BTreeMap<String, StoredCookie>;

/// Better Auth's default cookie prefix (the server does not override it).
const COOKIE_PREFIX: &str = "better-auth";

struct ParsedCookie {
    name: String,
    value: String,
    max_age: Option<i64>,
    expires_ms: Option<i64>,
}

/// True when the header sets at least one Better Auth cookie. Other cookies
/// alone never touch the stored jar (mirrors `hasBetterAuthCookies`).
pub(crate) fn has_better_auth_cookies(set_cookie: &str) -> bool {
    parse_set_cookie(set_cookie)
        .iter()
        .any(|cookie| strip_secure_prefix(&cookie.name).starts_with(COOKIE_PREFIX))
}

/// Merges a (possibly comma-joined) `Set-Cookie` header into `jar`: a
/// non-positive `Max-Age` or a past expiry deletes the cookie.
pub(crate) fn merge_set_cookie(jar: &mut CookieJar, set_cookie: &str, now_ms: u64) {
    let now = i64::try_from(now_ms).unwrap_or(i64::MAX);
    for cookie in parse_set_cookie(set_cookie) {
        if cookie.max_age.is_some_and(|age| age <= 0) {
            jar.remove(&cookie.name);
            continue;
        }
        let expires = match cookie.max_age {
            Some(age) => Some(now.saturating_add(age.saturating_mul(1_000))),
            None => cookie.expires_ms,
        };
        if expires.is_some_and(|at| at <= now) {
            jar.remove(&cookie.name);
            continue;
        }
        jar.insert(
            cookie.name,
            StoredCookie {
                value: cookie.value,
                expires_at_ms: expires.map(|at| u64::try_from(at).unwrap_or(0)),
            },
        );
    }
}

/// `Cookie` request header value from unexpired cookies (`getCookie`).
pub(crate) fn cookie_header(jar: &CookieJar, now_ms: u64) -> String {
    jar.iter()
        .filter(|(_, cookie)| cookie.expires_at_ms.is_none_or(|at| at > now_ms))
        .map(|(name, cookie)| format!("{name}={}", cookie.value))
        .collect::<Vec<_>>()
        .join("; ")
}

/// The OAuth state cookie value the browser needs (`getOAuthStateValue`).
pub(crate) fn oauth_state(jar: &CookieJar) -> Option<&str> {
    [
        format!("__Secure-{COOKIE_PREFIX}.oauth_state"),
        format!("{COOKIE_PREFIX}.oauth_state"),
    ]
    .iter()
    .find_map(|name| jar.get(name))
    .map(|cookie| cookie.value.as_str())
    .filter(|value| !value.is_empty())
}

fn strip_secure_prefix(name: &str) -> &str {
    name.strip_prefix("__Secure-")
        .or_else(|| name.strip_prefix("__Host-"))
        .unwrap_or(name)
}

/// Splits on commas that start a new `name=` pair, so `Expires` dates stay intact.
fn split_set_cookie(header: &str) -> Vec<&str> {
    let bytes = header.as_bytes();
    let mut parts = Vec::new();
    let mut start = 0;
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b',' {
            let mut j = i + 1;
            while j < bytes.len() && bytes[j] == b' ' {
                j += 1;
            }
            while j < bytes.len() && !matches!(bytes[j], b'=' | b';' | b',') {
                j += 1;
            }
            if j < bytes.len() && bytes[j] == b'=' {
                let part = header[start..i].trim();
                if !part.is_empty() {
                    parts.push(part);
                }
                start = i + 1;
                while start < bytes.len() && bytes[start] == b' ' {
                    start += 1;
                }
                i = start;
                continue;
            }
        }
        i += 1;
    }
    let last = header[start..].trim();
    if !last.is_empty() {
        parts.push(last);
    }
    parts
}

fn parse_set_cookie(header: &str) -> Vec<ParsedCookie> {
    split_set_cookie(header)
        .into_iter()
        .filter_map(|cookie| {
            let mut segments = cookie.split(';').map(str::trim);
            let (name, value) = segments.next()?.split_once('=')?;
            if name.is_empty() {
                return None;
            }
            let mut parsed = ParsedCookie {
                name: name.to_owned(),
                value: percent_decode(unquote(value)),
                max_age: None,
                expires_ms: None,
            };
            for attribute in segments {
                let (key, value) = attribute.split_once('=').unwrap_or((attribute, ""));
                match key.trim().to_ascii_lowercase().as_str() {
                    "max-age" => parsed.max_age = value.trim().parse().ok(),
                    "expires" => parsed.expires_ms = timestamp::parse_http_date_ms(value),
                    _ => (),
                }
            }
            Some(parsed)
        })
        .collect()
}

fn unquote(value: &str) -> &str {
    value
        .strip_prefix('"')
        .and_then(|inner| inner.strip_suffix('"'))
        .unwrap_or(value)
}

/// `decodeURIComponent` that keeps the input unchanged when it is not valid
/// percent-encoded UTF-8 (Better Auth's `tryDecode`).
fn percent_decode(value: &str) -> String {
    if !value.contains('%') {
        return value.to_owned();
    }
    let bytes = value.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' {
            let hex = bytes
                .get(i + 1..i + 3)
                .and_then(|pair| std::str::from_utf8(pair).ok())
                .and_then(|pair| u8::from_str_radix(pair, 16).ok());
            let Some(byte) = hex else {
                return value.to_owned();
            };
            out.push(byte);
            i += 3;
        } else {
            out.push(bytes[i]);
            i += 1;
        }
    }
    String::from_utf8(out).unwrap_or_else(|_| value.to_owned())
}

#[cfg(test)]
mod tests {
    use super::*;

    const NOW: u64 = 1_700_000_000_000;

    #[test]
    fn splits_comma_joined_headers_without_breaking_expiry_dates() {
        let header = "better-auth.session_token=abc%2Fdef.sig%3D; Max-Age=604800; Path=/; HttpOnly; SameSite=Lax, better-auth.state=xyz; Expires=Wed, 21 Oct 2099 07:28:00 GMT; Path=/";
        let mut jar = CookieJar::new();
        assert!(has_better_auth_cookies(header));
        merge_set_cookie(&mut jar, header, NOW);
        assert_eq!(
            jar.get("better-auth.session_token"),
            Some(&StoredCookie {
                value: "abc/def.sig=".into(),
                expires_at_ms: Some(NOW + 604_800_000),
            })
        );
        assert_eq!(
            jar.get("better-auth.state").map(|c| c.value.as_str()),
            Some("xyz")
        );
        assert_eq!(
            cookie_header(&jar, NOW),
            "better-auth.session_token=abc/def.sig=; better-auth.state=xyz"
        );
    }

    #[test]
    fn non_positive_max_age_and_past_expiry_delete_cookies() {
        let mut jar = CookieJar::new();
        merge_set_cookie(&mut jar, "better-auth.a=1, better-auth.b=2, other=3", NOW);
        merge_set_cookie(
            &mut jar,
            "better-auth.a=; Max-Age=0, better-auth.b=; Expires=Thu, 01 Jan 1970 00:00:00 GMT",
            NOW,
        );
        assert_eq!(jar.keys().collect::<Vec<_>>(), ["other"]);
    }

    #[test]
    fn expired_cookies_are_not_sent() {
        let mut jar = CookieJar::new();
        merge_set_cookie(
            &mut jar,
            "better-auth.short=1; Max-Age=1, better-auth.long=2",
            NOW,
        );
        assert_eq!(cookie_header(&jar, NOW + 1_000), "better-auth.long=2");
    }

    #[test]
    fn only_better_auth_cookies_count_and_oauth_state_is_found() {
        assert!(!has_better_auth_cookies("tracking=1; Path=/"));
        assert!(has_better_auth_cookies(
            "__Secure-better-auth.oauth_state=s; Path=/"
        ));
        let mut jar = CookieJar::new();
        merge_set_cookie(
            &mut jar,
            "__Secure-better-auth.oauth_state=\"st%20ate\"",
            NOW,
        );
        assert_eq!(oauth_state(&jar), Some("st ate"));
    }

    #[test]
    fn invalid_percent_encoding_is_kept_verbatim() {
        assert_eq!(percent_decode("100%"), "100%");
        assert_eq!(percent_decode("%E0%A4"), "%E0%A4");
        assert_eq!(percent_decode("a%20b"), "a b");
    }
}
