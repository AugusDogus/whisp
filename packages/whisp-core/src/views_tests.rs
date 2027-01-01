//! Friend row derivation, ported from the removed Expo app's
//! `apps/expo/src/hooks/useFriendRows.test.tsx` (in git history).
use super::*;
use crate::{MediaKind, RecipientDelivery};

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
        recipients: Vec::new(),
    }
}

#[test]
fn no_exchange_has_no_activity() {
    let rows = friend_rows(&[row("a")], &[], &[], &SentKinds::default(), None);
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
    let rows = friend_rows(&[row("a")], &inbox, &[], &SentKinds::default(), None);
    assert_eq!(rows[0].unread_count, 2, "group whisps are not counted");
    assert_eq!(
        rows[0].activity,
        Some(FriendActivity::Received {
            media_kind: Some(MediaKind::Video),
            at: at(T0 + 5),
            unread: true,
            replayed: false,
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
        friend_rows(&[friend.clone()], &[], &[], &SentKinds::default(), None)[0].activity,
        Some(FriendActivity::Sent {
            media_kind: Some(MediaKind::Photo),
            at: at(T0 + 10),
            opened: true,
            replayed: false,
        })
    );
    friend.last_sent_opened = Some(false);
    assert!(matches!(
        friend_rows(&[friend], &[], &[], &SentKinds::default(), None)[0].activity,
        Some(FriendActivity::Sent { opened: false, .. })
    ));
}

#[test]
fn received_and_opened_when_the_partner_was_last() {
    let mut friend = row("a");
    friend.last_activity_timestamp = Some(T0);
    friend.partner_last_activity_timestamp = Some(T0 + 10);
    assert_eq!(
        friend_rows(&[friend], &[], &[], &SentKinds::default(), None)[0].activity,
        Some(FriendActivity::Received {
            media_kind: None,
            at: at(T0 + 10),
            unread: false,
            replayed: false,
        })
    );
}

#[test]
fn friends_use_the_latest_verified_marker_after_media_deletion() {
    let mut friend = row("a");
    friend.last_activity_timestamp = Some(T0 + 10);
    friend.last_sent_opened = Some(true);
    friend.receipt_kind = Some(MediaKind::Video);
    let activity = |friend| {
        friend_rows(&[friend], &[], &[], &SentKinds::default(), None)[0]
            .activity
            .clone()
    };
    assert!(matches!(
        activity(friend.clone()),
        Some(FriendActivity::Sent {
            media_kind: Some(MediaKind::Video),
            opened: true,
            ..
        })
    ));
    friend.partner_last_activity_timestamp = Some(T0 + 20);
    assert!(matches!(
        activity(friend.clone()),
        Some(FriendActivity::Received {
            media_kind: Some(MediaKind::Video),
            unread: false,
            ..
        })
    ));
    let cached = serde_json::to_value(friend).unwrap();
    assert!(cached.get("receiptKind").is_none());
}

#[test]
fn pending_and_failed_jobs_override_the_row() {
    let rows = |status| {
        friend_rows(
            &[row("a")],
            &[],
            &[job("a", T0, status)],
            &SentKinds::default(),
            None,
        )
    };
    assert_eq!(
        rows(OutboxStatus::Sending {
            last_error: None,
            last_failure: None,
        })[0]
            .activity,
        Some(FriendActivity::Sending {
            media_kind: MediaKind::Video,
            state: PendingSendState::Uploading
        })
    );
    assert!(matches!(
        rows(OutboxStatus::Sending {
            last_error: Some("offline".into()),
            last_failure: Some(FailureReason::Offline),
        })[0]
            .activity,
        Some(FriendActivity::Sending {
            state: PendingSendState::Retrying,
            ..
        })
    ));
    assert!(matches!(
        rows(OutboxStatus::Blocked {
            reason: "x".into(),
            failure: FailureReason::Unknown,
        })[0]
            .activity,
        Some(FriendActivity::Sending {
            state: PendingSendState::Blocked,
            ..
        })
    ));
    assert_eq!(
        rows(OutboxStatus::Failed {
            reason: "x".into(),
            failure: FailureReason::Expired,
        })[0]
            .activity,
        Some(FriendActivity::SendFailed {
            media_kind: MediaKind::Video,
            failure: FailureReason::Expired,
        })
    );
}

#[test]
fn a_sent_job_that_skipped_a_friend_shows_failed_for_them_and_sent_for_others() {
    let mut sent = job("a", T0, OutboxStatus::Sent);
    sent.recipient_ids = vec!["a".into(), "b".into()];
    sent.recipients = vec![
        RecipientDelivery {
            user_id: "a".into(),
            status: RecipientStatus::Delivered,
        },
        RecipientDelivery {
            user_id: "b".into(),
            status: RecipientStatus::Skipped,
        },
    ];
    let rows = friend_rows(
        &[row("a"), row("b")],
        &[],
        &[sent],
        &SentKinds::default(),
        None,
    );
    assert!(matches!(
        rows[0].activity,
        Some(FriendActivity::Sent { opened: false, .. })
    ));
    assert_eq!(
        rows[1].activity,
        Some(FriendActivity::SendFailed {
            media_kind: MediaKind::Video,
            failure: FailureReason::RecipientUpdateRequired,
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
        friend_rows(&[friend.clone()], &[], &outbox, &SentKinds::default(), None)[0].activity,
        Some(FriendActivity::Sent {
            media_kind: Some(MediaKind::Video),
            at: at(T0 + 100),
            opened: false,
            replayed: false,
        })
    );
    // Sending to yourself always reads as opened and ignores the outbox.
    friend.id = "me".into();
    let outbox = [job("me", T0 + 100, OutboxStatus::Sent)];
    assert_eq!(
        friend_rows(&[friend], &[], &outbox, &SentKinds::default(), Some("me"))[0].activity,
        Some(FriendActivity::Sent {
            media_kind: None,
            at: at(T0),
            opened: true,
            replayed: false,
        })
    );
}

#[test]
fn the_newest_job_per_recipient_decides() {
    let outbox = [
        job(
            "a",
            T0,
            OutboxStatus::Failed {
                reason: "x".into(),
                failure: FailureReason::Unknown,
            },
        ),
        job(
            "a",
            T0 + 1,
            OutboxStatus::Sending {
                last_error: None,
                last_failure: None,
            },
        ),
    ];
    assert!(matches!(
        friend_rows(&[row("a")], &[], &outbox, &SentKinds::default(), None)[0].activity,
        Some(FriendActivity::Sending { .. })
    ));
}

#[test]
fn group_jobs_do_not_touch_friend_rows() {
    let mut group_job = job(
        "a",
        T0,
        OutboxStatus::Sending {
            last_error: None,
            last_failure: None,
        },
    );
    group_job.group_id = Some("g".into());
    assert_eq!(
        friend_rows(&[row("a")], &[], &[group_job], &SentKinds::default(), None)[0].activity,
        None
    );
}

#[test]
fn a_sent_whisp_keeps_its_saved_kind_once_its_job_is_gone() {
    let mut friend = row("a");
    friend.last_activity_timestamp = Some(T0);
    friend.last_message_id = Some(format!("job-{T0}"));
    let mut kinds = SentKinds::default();
    kinds.update(&[job("a", T0, OutboxStatus::Sent)], at(T0 + 1));
    assert_eq!(
        friend_rows(&[friend], &[], &[], &kinds, None)[0].activity,
        Some(FriendActivity::Sent {
            media_kind: Some(MediaKind::Video),
            at: at(T0),
            opened: false,
            replayed: false,
        })
    );
}

#[test]
fn a_sent_whisp_no_device_can_open_shows_as_sending_or_not_delivered() {
    let mut friend = row("a");
    friend.last_activity_timestamp = Some(T0 + 10);
    friend.last_sent_opened = Some(false);
    friend.last_mime_type = Some("video/mp4".into());
    friend.last_sent_delivery = Some(SentDelivery::Waiting);
    assert_eq!(
        friend_rows(&[friend.clone()], &[], &[], &SentKinds::default(), None)[0].activity,
        Some(FriendActivity::Sending {
            media_kind: MediaKind::Video,
            state: PendingSendState::Delivering
        })
    );
    friend.last_sent_delivery = Some(SentDelivery::Undeliverable);
    assert_eq!(
        friend_rows(&[friend.clone()], &[], &[], &SentKinds::default(), None)[0].activity,
        Some(FriendActivity::SendFailed {
            media_kind: MediaKind::Video,
            failure: FailureReason::NotDelivered
        })
    );
    // A newer whisp this device sent outranks the server's older one.
    let sent = job("a", T0 + 20, OutboxStatus::Sent);
    assert!(matches!(
        friend_rows(&[friend], &[], &[sent], &SentKinds::default(), None)[0].activity,
        Some(FriendActivity::Sent { opened: false, .. })
    ));
}

#[test]
fn friend_rows_read_the_server_delivery_state() {
    let friend: FriendRow = serde_json::from_value(serde_json::json!({
        "id": "a", "name": "a", "image": null, "lastSentDelivery": "undeliverable"
    }))
    .expect("row");
    assert_eq!(friend.last_sent_delivery, Some(SentDelivery::Undeliverable));
    assert_eq!(row("a").last_sent_delivery, None);
}
