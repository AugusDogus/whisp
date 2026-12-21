//! Two-account, cross-device end-to-end tests through the real Rust core and
//! the local server stack. Skipped (with a message) when the stack is down.
use serde_json::json;
use whisp_core::{
    CoreError, FailureReason, FriendActivity, HistoryFilter, MediaKind, OutboxStatus,
    PendingSendState, RecipientStatus, SendStep,
};
use whisp_native_e2e::{
    Check, Device, Stack, eventually, photo_bytes, retrying, transient, wait_for_whisp,
};

async fn open_and_check(device: &Device, delivery_id: &str, expected: &[u8]) {
    let name = &device.user.name;
    let opened = retrying(&format!("{name}: open_whisp"), || {
        device.core.open_whisp(delivery_id.to_owned())
    })
    .await;
    assert_eq!(opened.media_kind, MediaKind::Photo);
    let plaintext = std::fs::read(&opened.plaintext_path).expect("read plaintext");
    assert!(
        plaintext == expected,
        "decrypted bytes differ from the original capture"
    );
    device
        .core
        .confirm_unviewed(delivery_id.to_owned())
        .await
        .expect("exclusive view");
    retrying(&format!("{name}: acknowledge_viewed"), || {
        device.core.acknowledge_viewed(delivery_id.to_owned())
    })
    .await;
    retrying(&format!("{name}: release_whisp"), || {
        device.core.release_whisp(delivery_id.to_owned())
    })
    .await;
    assert!(
        !std::path::Path::new(&opened.plaintext_path).exists(),
        "release_whisp deletes the plaintext"
    );
}

#[tokio::test(flavor = "multi_thread")]
async fn photo_round_trip_between_two_accounts() {
    let Some(stack) = Stack::connect().await else {
        return;
    };
    let users = stack.seed(&["alice", "bob"]);
    let (alice_user, bob_user) = (&users[0], &users[1]);
    let alice = Device::sign_in(&stack, alice_user, "alice phone").await;
    let bob = Device::sign_in(&stack, bob_user, "bob phone").await;

    stack.befriend(alice_user, bob_user).await;
    let friends = retrying("alice: friends", || alice.core.friends()).await;
    assert!(
        friends.iter().any(|friend| friend.id == bob_user.id),
        "bob is alice's friend"
    );

    let photo = photo_bytes();
    let job = alice.enqueue_photo(&photo, &[bob_user]).await;
    assert_eq!(alice.drive_send(&stack, &job).await, SendStep::Sent);

    let item = wait_for_whisp(&bob, alice_user, &[]).await;
    assert_eq!(item.sender_name.as_deref(), Some(alice_user.name.as_str()));
    open_and_check(&bob, &item.delivery_id, &photo).await;

    let inbox = retrying("bob: refresh_inbox", || bob.core.refresh_inbox()).await;
    assert!(inbox.is_empty(), "inbox is empty after viewing: {inbox:?}");
}

#[tokio::test(flavor = "multi_thread")]
async fn both_direct_recipients_can_open_the_first_and_next_parallel_send() {
    let Some(stack) = Stack::connect().await else {
        return;
    };
    let users = stack.seed(&["alice", "bob", "carol"]);
    let (alice_user, bob_user, carol_user) = (&users[0], &users[1], &users[2]);
    let alice = Device::sign_in(&stack, alice_user, "alice phone").await;
    let bob = Device::sign_in(&stack, bob_user, "bob phone").await;
    let carol = Device::sign_in(&stack, carol_user, "carol phone").await;
    stack.befriend(alice_user, bob_user).await;
    stack.befriend(alice_user, carol_user).await;

    // Exercise both conversation creation and publishing to the established pair.
    let mut seen = Vec::new();
    for _ in 0..2 {
        let photo = photo_bytes();
        let job = alice.enqueue_photo(&photo, &[bob_user, carol_user]).await;
        assert_eq!(alice.drive_send(&stack, &job).await, SendStep::Sent);
        let first = wait_for_whisp(&bob, alice_user, &seen).await;
        open_and_check(&bob, &first.delivery_id, &photo).await;
        let second = wait_for_whisp(&carol, alice_user, &seen).await;
        assert_eq!(first.message_id, second.message_id);
        assert_ne!(first.delivery_id, second.delivery_id);
        open_and_check(&carol, &second.delivery_id, &photo).await;
        seen.push(first.message_id);
    }
}

#[tokio::test(flavor = "multi_thread")]
async fn second_device_registered_later_receives_new_whisps() {
    let Some(stack) = Stack::connect().await else {
        return;
    };
    let users = stack.seed(&["alice", "bob"]);
    let (alice_user, bob_user) = (&users[0], &users[1]);
    let alice = Device::sign_in(&stack, alice_user, "alice phone").await;
    let bob_phone = Device::sign_in(&stack, bob_user, "bob phone").await;
    stack.befriend(alice_user, bob_user).await;

    // A first whisp establishes the conversation with bob's only device.
    let first = photo_bytes();
    let job = alice.enqueue_photo(&first, &[bob_user]).await;
    assert_eq!(alice.drive_send(&stack, &job).await, SendStep::Sent);
    let first_item = wait_for_whisp(&bob_phone, alice_user, &[]).await;
    let before = retrying("sender's unopened receipt", || {
        alice
            .core
            .friend_history(bob_user.id.clone(), HistoryFilter::All, None)
    })
    .await;
    assert_eq!(before.entries[0].id, first_item.delivery_id);
    assert!(before.entries[0].opened_at.is_none());
    open_and_check(&bob_phone, &first_item.delivery_id, &first).await;

    // Bob signs in on a tablet later, with a separate session.
    let bob_again = stack.seed_exact(std::slice::from_ref(&bob_user.name));
    assert_eq!(bob_again[0].id, bob_user.id);
    let bob_tablet = Device::sign_in(&stack, &bob_again[0], "bob tablet").await;

    // This device never held the media. A surviving device can share only
    // the independently verified marker after the whisp has been consumed.
    let after = retrying("live receipt refresh", || {
        alice
            .core
            .refresh_friend_history(bob_user.id.clone(), HistoryFilter::All, before.clone())
    })
    .await;
    assert!(after.entries[0].opened_at.is_some());
    retrying("share the receipt with the tablet", || {
        alice.core.prepare_device()
    })
    .await;
    let timeline = retrying("tablet history", || {
        bob_tablet
            .core
            .friend_history(alice_user.id.clone(), HistoryFilter::All, None)
    })
    .await;
    assert_eq!(timeline.entries[0].id, first_item.delivery_id);
    assert!(timeline.entries[0].opened_at.is_some());
    let resolved = retrying("verify the tablet marker", || {
        bob_tablet
            .core
            .history_media(alice_user.id.clone(), timeline.clone())
    })
    .await;
    assert_eq!(resolved.entries[0].media_kind, Some(MediaKind::Photo));
    assert_eq!(
        bob_tablet.core.cached_friend_history(alice_user.id.clone()),
        Some(resolved)
    );
    assert!(
        retrying("tablet inbox", || bob_tablet.core.refresh_inbox())
            .await
            .is_empty()
    );

    let second = photo_bytes();
    let job = alice.enqueue_photo(&second, &[bob_user]).await;
    assert_eq!(alice.drive_send(&stack, &job).await, SendStep::Sent);
    let second_item = wait_for_whisp(
        &bob_tablet,
        alice_user,
        std::slice::from_ref(&first_item.message_id),
    )
    .await;
    open_and_check(&bob_tablet, &second_item.delivery_id, &second).await;
}

#[tokio::test(flavor = "multi_thread")]
async fn two_prepared_devices_get_exactly_one_display_before_acknowledgment() {
    let Some(stack) = Stack::connect().await else {
        return;
    };
    let users = stack.seed(&["alice", "bob"]);
    let (alice_user, bob_user) = (&users[0], &users[1]);
    let alice = Device::sign_in(&stack, alice_user, "alice phone").await;
    let phone = Device::sign_in(&stack, bob_user, "bob phone").await;
    let second = stack.seed_exact(std::slice::from_ref(&bob_user.name));
    let tablet = Device::sign_in(&stack, &second[0], "bob tablet").await;
    stack.befriend(alice_user, bob_user).await;
    let photo = photo_bytes();
    let job = alice.enqueue_photo(&photo, &[bob_user]).await;
    assert_eq!(alice.drive_send(&stack, &job).await, SendStep::Sent);
    let id = wait_for_whisp(&phone, alice_user, &[]).await.delivery_id;
    assert_eq!(
        wait_for_whisp(&tablet, alice_user, &[]).await.delivery_id,
        id
    );
    let first = retrying("prepare phone", || phone.core.open_whisp(id.clone())).await;
    let other = retrying("prepare tablet", || tablet.core.open_whisp(id.clone())).await;
    let claims = tokio::join!(
        phone.core.confirm_unviewed(id.clone()),
        tablet.core.confirm_unviewed(id.clone())
    );
    let (winner, shown, denied) = match claims {
        (
            Ok(()),
            Err(CoreError::Server {
                failure: Some(FailureReason::AlreadyViewed),
                ..
            }),
        ) => (phone, first, other),
        (
            Err(CoreError::Server {
                failure: Some(FailureReason::AlreadyViewed),
                ..
            }),
            Ok(()),
        ) => (tablet, other, first),
        result => panic!("expected one winner and one already-viewed failure: {result:?}"),
    };
    assert!(!std::path::Path::new(&denied.plaintext_path).exists());
    assert!(std::fs::read(&shown.plaintext_path).expect("claimed file") == photo);
    winner
        .core
        .acknowledge_viewed(id.clone())
        .await
        .expect("acknowledge");
    winner.core.release_whisp(id).await.expect("cleanup");
}

#[tokio::test(flavor = "multi_thread")]
async fn reply_from_a_joiner_reaches_the_creators_new_phone() {
    let Some(stack) = Stack::connect().await else {
        return;
    };
    let users = stack.seed(&["alice", "bob"]);
    let (alice_user, bob_user) = (&users[0], &users[1]);
    let original = Device::sign_in(&stack, alice_user, "original").await;
    let bob = Device::sign_in(&stack, bob_user, "friend").await;
    stack.befriend(alice_user, bob_user).await;

    let first = photo_bytes();
    let job = original.enqueue_photo(&first, &[bob_user]).await;
    assert_eq!(original.drive_send(&stack, &job).await, SendStep::Sent);
    let item = wait_for_whisp(&bob, alice_user, &[]).await;
    open_and_check(&bob, &item.delivery_id, &first).await;

    // Bob joined Alice's conversation. His reply must invite her new phone.
    let again = stack.seed_exact(std::slice::from_ref(&alice_user.name));
    assert_eq!(again[0].id, alice_user.id);
    let phone = Device::sign_in(&stack, &again[0], "replacement").await;
    let reply = photo_bytes();
    let job = bob.enqueue_photo(&reply, &[alice_user]).await;
    assert_eq!(bob.drive_send(&stack, &job).await, SendStep::Sent);
    let item = wait_for_whisp(&phone, bob_user, &[]).await;
    open_and_check(&phone, &item.delivery_id, &reply).await;
    let inbox = retrying("original: refresh_inbox", || original.core.refresh_inbox()).await;
    assert!(inbox.is_empty(), "the reply was viewed on the new phone");
}

/// What `device`'s friend list shows for `friend`.
async fn activity_with(
    device: &Device,
    friend: &whisp_native_e2e::SeededUser,
) -> Option<FriendActivity> {
    let friends = retrying(&format!("{}: friends", device.user.name), || {
        device.core.friends()
    })
    .await;
    friends
        .into_iter()
        .find(|row| row.id == friend.id)
        .unwrap_or_else(|| panic!("{} is {}'s friend", friend.name, device.user.name))
        .activity
}

/// Bob reinstalls whisp before opening alice's whisp. The new install was not
/// in the conversation when it was sent, so it cannot open it: it is hidden
/// there, and alice (whose old phone of bob's is removed) sees it as still
/// sending, until alice's app shares its key again on the next foreground.
#[tokio::test(flavor = "multi_thread")]
async fn a_whisp_sent_before_a_reinstall_opens_once_the_senders_app_shares_its_key() {
    let Some(stack) = Stack::connect().await else {
        return;
    };
    let users = stack.seed(&["alice", "bob"]);
    let (alice_user, bob_user) = (&users[0], &users[1]);
    let alice = Device::sign_in(&stack, alice_user, "alice phone").await;
    let bob_before = Device::sign_in(&stack, bob_user, "bob before reinstall").await;
    stack.befriend(alice_user, bob_user).await;

    let photo = photo_bytes();
    let job = alice.enqueue_photo(&photo, &[bob_user]).await;
    assert_eq!(alice.drive_send(&stack, &job).await, SendStep::Sent);
    let unopened = wait_for_whisp(&bob_before, alice_user, &[]).await;

    // The reinstall: a fresh install (new data, new keys) and a new session.
    let bob_again = stack.seed_exact(std::slice::from_ref(&bob_user.name));
    let bob = Device::sign_in(&stack, &bob_again[0], "bob after reinstall").await;
    let devices = retrying("bob: devices", || bob.core.devices()).await;
    let old = devices
        .iter()
        .find(|device| !device.is_current)
        .expect("the install before the reinstall is still registered");
    retrying("bob: remove the old install", || {
        bob.core.revoke_device(old.id.clone())
    })
    .await;
    drop(bob_before);

    let inbox = retrying("bob: refresh_inbox", || bob.core.refresh_inbox()).await;
    assert!(
        inbox.iter().all(|item| item.sender_id != alice_user.id),
        "a whisp this install cannot open yet is hidden: {inbox:?}"
    );
    assert_eq!(
        activity_with(&bob, alice_user).await,
        None,
        "bob's row for alice leaves it out too, rather than showing it as received"
    );
    assert!(
        matches!(
            activity_with(&alice, bob_user).await,
            Some(FriendActivity::Sending {
                state: PendingSendState::Delivering,
                ..
            })
        ),
        "alice sees the whisp as still sending"
    );

    // Alice's app comes to the foreground.
    let shared = retrying("alice: reshare_sent_keys", || {
        alice.core.reshare_sent_keys()
    })
    .await;
    assert_eq!(shared, 1, "alice shares the one unopened whisp's key");

    let item = wait_for_whisp(&bob, alice_user, &[]).await;
    assert_eq!(item.message_id, unopened.message_id, "the same whisp");
    open_and_check(&bob, &item.delivery_id, &photo).await;
    assert!(
        matches!(
            activity_with(&alice, bob_user).await,
            Some(FriendActivity::Sent { opened: true, .. })
        ),
        "alice sees it opened"
    );
    let shared = retrying("alice: reshare_sent_keys again", || {
        alice.core.reshare_sent_keys()
    })
    .await;
    assert_eq!(shared, 0, "an opened whisp is not shared again");
}

#[tokio::test(flavor = "multi_thread")]
async fn sends_to_a_user_who_blocked_the_sender_are_refused() {
    let Some(stack) = Stack::connect().await else {
        return;
    };
    let users = stack.seed(&["alice", "bob"]);
    let (alice_user, bob_user) = (&users[0], &users[1]);
    let alice = Device::sign_in(&stack, alice_user, "alice phone").await;
    let bob = Device::sign_in(&stack, bob_user, "bob phone").await;
    stack.befriend(alice_user, bob_user).await;

    stack
        .trpc(
            bob_user,
            "safety.block",
            true,
            json!({ "userId": alice_user.id }),
        )
        .await;
    let friends = retrying("alice: friends", || alice.core.friends()).await;
    assert!(
        friends.iter().all(|friend| friend.id != bob_user.id),
        "the block removed the friendship"
    );

    let job = alice.enqueue_photo(&photo_bytes(), &[bob_user]).await;
    let step = alice.drive_send(&stack, &job).await;
    assert!(
        matches!(step, SendStep::Blocked { .. } | SendStep::Failed { .. }),
        "a send to a user who blocked the sender must be refused, got {step:?}"
    );

    let inbox = retrying("bob: refresh_inbox", || bob.core.refresh_inbox()).await;
    assert!(
        inbox.iter().all(|item| item.sender_id != alice_user.id),
        "nothing from alice reached bob"
    );
}

#[tokio::test(flavor = "multi_thread")]
async fn friends_who_cannot_receive_yet_are_skipped_while_the_rest_get_the_whisp() {
    let Some(stack) = Stack::connect().await else {
        return;
    };
    // carol never opened a native build, so she has no encryption device.
    let users = stack.seed(&["alice", "bob", "carol"]);
    let (alice_user, bob_user, carol_user) = (&users[0], &users[1], &users[2]);
    let alice = Device::sign_in(&stack, alice_user, "alice phone").await;
    let bob = Device::sign_in(&stack, bob_user, "bob phone").await;
    stack.befriend(alice_user, bob_user).await;
    stack.befriend(alice_user, carol_user).await;
    let friends = retrying("alice: friends", || alice.core.friends()).await;
    let ready = |id: &str| {
        friends
            .iter()
            .find(|friend| friend.id == id)
            .map(|friend| friend.encryption_ready)
    };
    assert_eq!(ready(&bob_user.id), Some(true));
    assert_eq!(ready(&carol_user.id), Some(false), "carol needs an update");

    let photo = photo_bytes();
    let job = alice.enqueue_photo(&photo, &[bob_user, carol_user]).await;
    assert_eq!(alice.drive_send(&stack, &job).await, SendStep::Sent);
    let outbox = retrying("alice: outbox", || alice.core.outbox()).await;
    let item = outbox
        .iter()
        .find(|item| item.job_id == job)
        .expect("sent job");
    assert_eq!(item.status, OutboxStatus::Sent);
    let status = |id: &str| {
        item.recipients
            .iter()
            .find(|recipient| recipient.user_id == id)
            .map(|recipient| recipient.status)
    };
    assert_eq!(status(&bob_user.id), Some(RecipientStatus::Delivered));
    assert_eq!(status(&carol_user.id), Some(RecipientStatus::Skipped));
    let friends = retrying("alice: friends", || alice.core.friends()).await;
    assert!(matches!(
        friends
            .iter()
            .find(|friend| friend.id == carol_user.id)
            .and_then(|friend| friend.activity.clone()),
        Some(FriendActivity::SendFailed {
            failure: FailureReason::RecipientUpdateRequired,
            ..
        })
    ));
    let delivered = wait_for_whisp(&bob, alice_user, &[]).await;
    open_and_check(&bob, &delivered.delivery_id, &photo).await;

    // A send nobody can receive fails without uploading anything.
    let job = alice.enqueue_photo(&photo_bytes(), &[carol_user]).await;
    assert!(matches!(
        alice.drive_send(&stack, &job).await,
        SendStep::Failed { .. }
    ));
    let outbox = retrying("alice: outbox", || alice.core.outbox()).await;
    assert!(matches!(
        outbox
            .iter()
            .find(|item| item.job_id == job)
            .map(|item| &item.status),
        Some(OutboxStatus::Failed {
            failure: FailureReason::RecipientUpdateRequired,
            ..
        })
    ));
}

/// The latest snapshot a listener received.
#[derive(Clone, Default)]
struct Latest<T>(std::sync::Arc<std::sync::Mutex<Option<T>>>);

impl<T: Clone> Latest<T> {
    fn get(&self) -> Option<T> {
        self.0.lock().expect("latest").clone()
    }
}

impl whisp_core::InboxListener for Latest<Vec<whisp_core::InboxItem>> {
    fn on_inbox_changed(&self, items: Vec<whisp_core::InboxItem>) {
        *self.0.lock().expect("latest") = Some(items);
    }
}

impl whisp_core::FriendRequestsListener for Latest<Vec<whisp_core::FriendRequest>> {
    fn on_friend_requests_changed(&self, requests: Vec<whisp_core::FriendRequest>) {
        *self.0.lock().expect("latest") = Some(requests);
    }
}

#[tokio::test(flavor = "multi_thread")]
async fn a_foregrounded_app_sees_new_whisps_and_requests_without_refreshing() {
    let Some(stack) = Stack::connect().await else {
        return;
    };
    let users = stack.seed(&["alice", "bob", "carol"]);
    let (alice_user, bob_user, carol_user) = (&users[0], &users[1], &users[2]);
    let alice = Device::sign_in(&stack, alice_user, "alice phone").await;
    let bob = Device::sign_in(&stack, bob_user, "bob phone").await;
    stack.befriend(alice_user, bob_user).await;
    let inbox = Latest::default();
    let requests = Latest::default();
    let _inbox = bob.core.subscribe_inbox(Box::new(inbox.clone()));
    let _requests = bob
        .core
        .subscribe_friend_requests(Box::new(requests.clone()));
    // Bob's app is open: it holds live updates and never refreshes by hand.
    let _live = std::sync::Arc::clone(&bob.core).start_live_updates().await;

    let job = alice.enqueue_photo(&photo_bytes(), &[bob_user]).await;
    assert_eq!(alice.drive_send(&stack, &job).await, SendStep::Sent);
    stack
        .trpc(
            carol_user,
            "friends.sendRequest",
            true,
            json!({ "toUserId": bob_user.id }),
        )
        .await;

    eventually(
        "bob's open app shows alice's whisp and carol's friend request without a refresh",
        || async {
            let whisp = inbox
                .get()
                .is_some_and(|items| items.iter().any(|item| item.sender_id == alice_user.id));
            let request = requests
                .get()
                .is_some_and(|rows| rows.iter().any(|row| row.from_user_id == carol_user.id));
            if whisp && request {
                Check::Done(())
            } else {
                Check::NotYet(format!(
                    "whisp from alice listed: {whisp}, request from carol listed: {request}"
                ))
            }
        },
    )
    .await;
}

/// The value of a call that ran concurrently with others, or `None` after a
/// [`transient`] failure (load), which the caller retries on its own. Any other
/// failure is a bug and fails the test.
fn settle<T>(what: &str, result: Result<T, CoreError>) -> Option<T> {
    match result {
        Ok(value) => Some(value),
        Err(error) if transient(&error) => {
            eprintln!("{what} failed transiently, retrying alone: {error:?}");
            None
        }
        Err(error) => panic!("{what} failed: {error:?}"),
    }
}

/// The viewer opens the next whisp ahead while it acknowledges the one on
/// screen; both are from the same sender, so they share an MLS conversation.
#[tokio::test(flavor = "multi_thread")]
async fn the_next_whisp_opens_while_the_current_one_is_acknowledged() {
    let Some(stack) = Stack::connect().await else {
        return;
    };
    let users = stack.seed(&["alice", "bob"]);
    let (alice_user, bob_user) = (&users[0], &users[1]);
    let alice = Device::sign_in(&stack, alice_user, "alice phone").await;
    let bob = Device::sign_in(&stack, bob_user, "bob phone").await;
    stack.befriend(alice_user, bob_user).await;
    let mut photos = Vec::new();
    let mut items: Vec<whisp_core::InboxItem> = Vec::new();
    for _ in 0..2 {
        let photo = photo_bytes();
        let job = alice.enqueue_photo(&photo, &[bob_user]).await;
        assert_eq!(alice.drive_send(&stack, &job).await, SendStep::Sent);
        let seen: Vec<String> = items.iter().map(|item| item.message_id.clone()).collect();
        items.push(wait_for_whisp(&bob, alice_user, &seen).await);
        photos.push(photo);
    }
    let (current, next) = (&items[0].delivery_id, &items[1].delivery_id);
    let opened = retrying("bob: open the current whisp", || {
        bob.core.open_whisp(current.clone())
    })
    .await;
    assert!(std::fs::read(&opened.plaintext_path).expect("plaintext") == photos[0]);

    bob.core
        .confirm_unviewed(current.clone())
        .await
        .expect("claim first");
    let (acknowledged, ahead, refreshed) = tokio::join!(
        bob.core.acknowledge_viewed(current.clone()),
        bob.core.open_whisp(next.clone()),
        bob.core.refresh_inbox(),
    );
    // Running at once must not cause failures; load may (a request timing
    // out), and such a call is retried on its own afterwards.
    if settle(
        "acknowledging the current whisp while the next opens",
        acknowledged,
    )
    .is_none()
    {
        retrying("bob: acknowledge the current whisp", || {
            bob.core.acknowledge_viewed(current.clone())
        })
        .await;
    }
    let ahead = match settle(
        "opening the next whisp while the current is acknowledged",
        ahead,
    ) {
        Some(ahead) => ahead,
        None => {
            retrying("bob: open the next whisp", || {
                bob.core.open_whisp(next.clone())
            })
            .await
        }
    };
    settle("refreshing while opening and acknowledging", refreshed);
    assert!(
        std::fs::read(&ahead.plaintext_path).expect("plaintext") == photos[1],
        "the whisp opened ahead decrypts to its own capture"
    );
    retrying("bob: release the current whisp", || {
        bob.core.release_whisp(current.clone())
    })
    .await;
    open_and_check(&bob, next, &photos[1]).await;
    let inbox = retrying("bob: refresh_inbox", || bob.core.refresh_inbox()).await;
    assert!(inbox.is_empty(), "both whisps were read: {inbox:?}");
}
