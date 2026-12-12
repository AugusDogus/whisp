use super::*;

fn parse(link: &str) -> Option<String> {
    parse_add_friend_link(link.into())
}

#[test]
fn builds_the_link_for_a_username() {
    assert_eq!(
        add_friend_link("maya.chen_1".into()).as_deref(),
        Some("whisp://add/maya.chen_1")
    );
    assert_eq!(
        add_friend_link("  @maya ".into()).as_deref(),
        Some("whisp://add/maya")
    );
    assert_eq!(
        add_friend_link("Old Name#1234".into()).as_deref(),
        Some("whisp://add/Old%20Name%231234")
    );
    assert_eq!(add_friend_link(" @ ".into()), None);
    assert_eq!(add_friend_link("a".repeat(65)), None);
}

#[test]
fn reads_the_username_from_a_link() {
    assert_eq!(parse("whisp://add/maya").as_deref(), Some("maya"));
    assert_eq!(parse("  WHISP://Add/maya/ ").as_deref(), Some("maya"));
    assert_eq!(
        parse("whisp://add/@maya?from=qr#top").as_deref(),
        Some("maya")
    );
    assert_eq!(parse("whisp://add/%40maya").as_deref(), Some("maya"));
    assert_eq!(
        parse("whisp://add/Old%20Name%231234").as_deref(),
        Some("Old Name#1234")
    );
    assert_eq!(
        parse(&format!("whisp://add/{}", "a".repeat(64))).map(|name| name.len()),
        Some(64)
    );
}

#[test]
fn round_trips_every_username_it_builds() {
    for name in ["maya", "a.b_c-d~e", "Old Name#1234", "zoë", "x/y?z"] {
        let link = add_friend_link(name.into()).expect("link");
        assert_eq!(parse(&link).as_deref(), Some(name), "{link}");
    }
}

#[test]
fn rejects_other_links_and_unusable_names() {
    for link in [
        "",
        "maya",
        "@maya",
        "whisp://",
        "whisp://add",
        "whisp://add/",
        "whisp://add/@",
        "whisp://add/%20",
        "whisp://add/maya/extra",
        "whisp://addx/maya",
        "whisp://auth/callback?token=x",
        "https://whisp.chat/add/maya",
        "whispx://add/maya",
        "whisp://add/%E0%A4",
        "whisp://add/%zz",
        "whisp://add/%4",
        "whisp://add/a%0Ab",
    ] {
        assert_eq!(parse(link), None, "{link:?}");
    }
    assert_eq!(parse(&format!("whisp://add/{}", "a".repeat(65))), None);
}
