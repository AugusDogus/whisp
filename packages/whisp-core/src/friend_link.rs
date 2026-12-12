//! `whisp://add/<username>`: the link in a friend's QR code. Both apps build
//! and read it here so a code made on one platform scans on the other.

const PREFIX: &str = "whisp://add/";
/// `search_users` accepts 1 to 64 characters.
const MAX_USERNAME: usize = 64;

/// The link for `username` (a leading "@" and surrounding spaces dropped),
/// percent-encoded so legacy names with `#` or spaces survive. `None` when
/// nothing a search would accept is left.
#[uniffi::export]
pub fn add_friend_link(username: String) -> Option<String> {
    let username = clean(&username)?;
    let mut link = String::from(PREFIX);
    for byte in username.bytes() {
        if byte.is_ascii_alphanumeric() || matches!(byte, b'-' | b'.' | b'_' | b'~') {
            link.push(char::from(byte));
        } else {
            link.push_str(&format!("%{byte:02X}"));
        }
    }
    Some(link)
}

/// The username in a `whisp://add/<username>` link, ready for `search_users`.
/// Scheme and host match case-insensitively; a query, fragment or trailing
/// "/" is ignored. `None` for any other link or an unusable username.
#[uniffi::export]
pub fn parse_add_friend_link(link: String) -> Option<String> {
    let link = link.trim();
    let head = link.get(..PREFIX.len())?;
    if !head.eq_ignore_ascii_case(PREFIX) {
        return None;
    }
    let rest = &link[PREFIX.len()..];
    let path = rest.split(['?', '#']).next().unwrap_or_default();
    let segment = path.strip_suffix('/').unwrap_or(path);
    if segment.contains('/') {
        return None;
    }
    clean(&percent_decode(segment)?)
}

/// Trimmed, without one leading "@", 1 to 64 UTF-16 units, no control characters.
fn clean(username: &str) -> Option<String> {
    let trimmed = username.trim();
    let name = trimmed.strip_prefix('@').unwrap_or(trimmed).trim();
    let length = name.encode_utf16().count();
    if length == 0 || length > MAX_USERNAME || name.chars().any(char::is_control) {
        return None;
    }
    Some(name.to_owned())
}

fn percent_decode(text: &str) -> Option<String> {
    let bytes = text.as_bytes();
    let mut decoded = Vec::with_capacity(bytes.len());
    let mut index = 0;
    while index < bytes.len() {
        if bytes[index] == b'%' {
            let hex = text.get(index + 1..index + 3)?;
            decoded.push(u8::from_str_radix(hex, 16).ok()?);
            index += 3;
        } else {
            decoded.push(bytes[index]);
            index += 1;
        }
    }
    String::from_utf8(decoded).ok()
}

#[cfg(test)]
#[path = "friend_link_tests.rs"]
mod tests;
