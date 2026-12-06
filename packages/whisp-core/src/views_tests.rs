//! Friend row derivation, ported from `apps/expo/src/hooks/useFriendRows.test.tsx`.
use super::*;
use crate::MediaKind;

const T0: i64 = 1_700_000_000_000;

fn row(id: &str) -> FriendRow {
    serde_json::from_value(serde_json::json!({"id": id, "name": id, "image": null})).expect("row")
}

fn at(ms: i64) -> SystemTime {
    crate::timestamp::system_time(ms)
}

fn unread(sender: &str, ms: i64, kind: Option<MediaKind>) -> InboxItem {
    InboxItem {
        delivery_id: format!("d-{sender}-{ms}"),
        message_id: format!("m-{ms}"),
        sender_id: sender.into(),
        sender_name: None,
        received_at: at(ms),
        media_kind: kind,
        group_id: None,
    }
}

fn job(recipient: &str, ms: i64, status: OutboxStatus) -> OutboxItem {
    OutboxItem {
        job_id: format!("job-{ms}"),
        media_kind: MediaKind::Video,
        recipient_ids: vec![recipient.into()],
        created_at: at(ms),
        status,
        group_id: None,
    }
}

#[test]
fn no_exchange_has_no_activity() {
    let rows = friend_rows(&[row("a")], &[], &[], None);
    assert_eq!(rows[0].activity, None);
    assert_eq!(rows[0].unread_count, 0);
}

#[test]
fn unread_direct_whisps_are_counted_and_latest_wins() {
    let mut group = unread("a", T0 + 9, None);
    group.group_id = Some("g".into());
    let inbox = [
        unread("a", T0, Some(MediaKind::Photo)),
        unread("a", T0 + 5, Some(MediaKind::Video)),
        group,
    ];
    let rows = friend_rows(&[row("a")], &inbox, &[], None);
    assert_eq!(rows[0].unread_count, 2, "group whisps are not counted");
    assert_eq!(
        rows[0].activity,
        Some(FriendActivity::Received {
            media_kind: Some(MediaKind::Video),
            at: at(T0 + 5),
            unread: true
        })
    );
}

#[test]
fn sent_last_reports_opened_from_the_server() {
    let mut friend = row("a");
    friend.last_activity_timestamp = Some(T0 + 10);
    friend.partner_last_activity_timestamp = Some(T0);
    friend.last_sent_opened = Some(true);
    friend.last_mime_type = Some("image/jpeg".into());
    assert_eq!(
        friend_rows(&[friend.clone()], &[], &[], None)[0].activity,
        Some(FriendActivity::Sent {
            media_kind: Some(MediaKind::Photo),
            at: at(T0 + 10),
            opened: true
        })
    );
    friend.last_sent_opened = Some(false);
    assert!(matches!(
        friend_rows(&[friend], &[], &[], None)[0].activity,
        Some(FriendActivity::Sent { opened: false, .. })
    ));
}

#[test]
fn received_and_opened_when_the_partner_was_last() {
    let mut friend = row("a");
    friend.last_activity_timestamp = Some(T0);
    friend.partner_last_activity_timestamp = Some(T0 + 10);
    assert_eq!(
        friend_rows(&[friend], &[], &[], None)[0].activity,
        Some(FriendActivity::Received {
            media_kind: None,
            at: at(T0 + 10),
            unread: false
        })
    );
}

#[test]
fn pending_and_failed_jobs_override_the_row() {
    let rows = |status| friend_rows(&[row("a")], &[], &[job("a", T0, status)], None);
    assert_eq!(
        rows(OutboxStatus::Sending { last_error: None })[0].activity,
        Some(FriendActivity::Sending {
            media_kind: MediaKind::Video,
            state: PendingSendState::Uploading
        })
    );
    assert!(matches!(
        rows(OutboxStatus::Sending {
            last_error: Some("offline".into())
        })[0]
            .activity,
        Some(FriendActivity::Sending {
            state: PendingSendState::Retrying,
            ..
        })
    ));
    assert!(matches!(
        rows(OutboxStatus::Blocked { reason: "x".into() })[0].activity,
        Some(FriendActivity::Sending {
            state: PendingSendState::Blocked,
            ..
        })
    ));
    assert_eq!(
        rows(OutboxStatus::Failed { reason: "x".into() })[0].activity,
        Some(FriendActivity::SendFailed {
            media_kind: MediaKind::Video
        })
    );
}

#[test]
fn a_sent_job_newer_than_the_server_shows_sent_not_opened() {
    let mut friend = row("a");
    friend.last_activity_timestamp = Some(T0);
    friend.last_sent_opened = Some(true);
    let outbox = [job("a", T0 + 100, OutboxStatus::Sent)];
    assert_eq!(
        friend_rows(&[friend.clone()], &[], &outbox, None)[0].activity,
        Some(FriendActivity::Sent {
            media_kind: Some(MediaKind::Video),
            at: at(T0 + 100),
            opened: false
        })
    );
    // Sending to yourself always reads as opened and ignores the outbox.
    friend.id = "me".into();
    let outbox = [job("me", T0 + 100, OutboxStatus::Sent)];
    assert_eq!(
        friend_rows(&[friend], &[], &outbox, Some("me"))[0].activity,
        Some(FriendActivity::Sent {
            media_kind: None,
            at: at(T0),
            opened: true
        })
    );
}

#[test]
fn the_newest_job_per_recipient_decides() {
    let outbox = [
        job("a", T0, OutboxStatus::Failed { reason: "x".into() }),
        job("a", T0 + 1, OutboxStatus::Sending { last_error: None }),
    ];
    assert!(matches!(
        friend_rows(&[row("a")], &[], &outbox, None)[0].activity,
        Some(FriendActivity::Sending { .. })
    ));
}

#[test]
fn group_jobs_do_not_touch_friend_rows() {
    let mut group_job = job("a", T0, OutboxStatus::Sending { last_error: None });
    group_job.group_id = Some("g".into());
    assert_eq!(
        friend_rows(&[row("a")], &[], &[group_job], None)[0].activity,
        None
    );
}
