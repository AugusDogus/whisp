use serde_json::Value;
use std::{fs, sync::atomic::Ordering};
use whisp_mls::*;

#[path = "support/send_fixture.rs"]
mod fixture;
#[path = "support/send_harness.rs"]
mod harness;
use fixture::replace_phase;
use harness::{Capabilities, Recipient, SendHarness};

#[test]
fn native_send_recovers_accepted_append_without_a_second_application() {
    for recipient in [Recipient::Peer, Recipient::SelfOnly] {
        for capabilities in [
            Capabilities::Legacy,
            Capabilities::InlineIdentity,
            Capabilities::AtomicBegin,
        ] {
            let h = SendHarness::new(recipient, capabilities);
            h.faults.lose_append.store(true, Ordering::SeqCst);
            h.prepare(b"private media");
            assert_eq!(h.f.advance()["failure"]["disposition"], "retry");
            assert_eq!(h.f.advance()["stage"], "continue");
            h.complete_upload();
            assert_eq!(h.appended.lock().unwrap().len(), 1);
            if recipient == Recipient::Peer {
                h.verify_first_at_peer(b"private media");
            }
        }
    }
}

#[test]
fn atomic_begin_conflict_retries_before_recovering_a_lost_append_response() {
    for recipient in [Recipient::Peer, Recipient::SelfOnly] {
        let h = SendHarness::new(recipient, Capabilities::AtomicBegin);
        h.faults.conflict.store(true, Ordering::SeqCst);
        h.faults.lose_append.store(true, Ordering::SeqCst);
        h.prepare(b"private media");
        assert_eq!(h.f.advance()["failure"]["disposition"], "retry");
        assert_eq!(h.f.advance()["stage"], "continue");
        assert_eq!(
            &h.routes.lock().unwrap()[..4],
            [
                "/api/trpc/mls.prepare",
                "/api/trpc/mls.beginSend",
                "/api/trpc/mls.sync",
                "/api/trpc/mls.beginSend",
            ]
        );
        h.complete_upload();
        assert_eq!(h.appended.lock().unwrap().len(), 1);
        if recipient == Recipient::Peer {
            h.verify_first_at_peer(b"private media");
        }
    }
}

#[test]
fn native_send_avoids_redundant_requests_but_rechecks_resumed_uploads() {
    for capabilities in [Capabilities::InlineIdentity, Capabilities::AtomicBegin] {
        let h = SendHarness::new(Recipient::SelfOnly, capabilities);
        let checkpoint = h.prepare(b"private media");
        assert_eq!(h.f.advance()["stage"], "continue");
        let expected = match capabilities {
            Capabilities::AtomicBegin => vec![
                "/api/trpc/mls.prepare",
                "/api/trpc/mls.beginSend",
                "/api/trpc/mls.append",
            ],
            _ => vec![
                "/api/trpc/mls.prepare",
                "/api/trpc/mls.sync",
                "/api/trpc/mls.begin",
                "/api/trpc/mls.append",
            ],
        };
        assert_eq!(*h.routes.lock().unwrap(), expected);
        if capabilities == Capabilities::AtomicBegin {
            fs::write(h.f.dir().join("job.age"), checkpoint).unwrap();
            let before = h.routes.lock().unwrap().len();
            assert_eq!(h.f.advance()["stage"], "continue");
            assert_eq!(
                &h.routes.lock().unwrap()[before..],
                ["/api/trpc/mls.prepare", "/api/trpc/mls.beginSend"]
            );
        }
        let state_path =
            h.f.root
                .join("conversations")
                .join(format!("{}.age", h.conversation));
        let before = fs::read(&state_path).unwrap();
        let descriptors: Value = serde_json::from_str(&h.sync()).unwrap();
        assert_eq!(descriptors[&h.f.id]["messageId"], h.f.id);
        assert_eq!(fs::read(&state_path).unwrap(), before);
        let cached: Value = serde_json::from_str(&h.descriptor().unwrap()).unwrap();
        assert_eq!(cached, descriptors[&h.f.id]);
        h.complete_upload();
        assert_eq!(h.sync(), "{}");
        assert!(h.descriptor().is_none());
    }
}

fn established_peer() -> SendHarness {
    let h = SendHarness::new(Recipient::Peer, Capabilities::Applications);
    h.prepare(b"private media");
    assert_eq!(h.f.advance()["stage"], "continue");
    assert_eq!(
        *h.routes.lock().unwrap(),
        [
            "/api/trpc/mls.prepare",
            "/api/trpc/mls.beginSend",
            "/api/trpc/mls.append"
        ]
    );
    h.complete_upload();
    h.verify_first_at_peer(b"private media");
    h
}

#[test]
fn native_second_send_uses_application_capability_without_another_commit() {
    let mut h = established_peer();
    h.next_send();
    let before = h.routes.lock().unwrap().len();
    assert_eq!(h.f.advance()["stage"], "continue");
    assert_eq!(
        &h.routes.lock().unwrap()[before..],
        ["/api/trpc/mls.prepare", "/api/trpc/mls.publishApplication"]
    );
    h.complete_upload();
    assert_eq!(h.appended.lock().unwrap().len(), 1);
    let applications = h.applications.lock().unwrap();
    assert_eq!(applications.len(), 1);
    h.verify_at_peer(
        applications[0]["ciphertext"].as_str().unwrap(),
        b"second private media",
    );
}

#[test]
fn native_send_recovers_application_ack_before_job_checkpoint_without_duplicate_commit() {
    let mut h = established_peer();
    h.next_send();
    assert_eq!(h.f.advance()["stage"], "continue");
    // Simulate a crash after publishApplication settled in conversation state,
    // before job.age moved past its finalized Publish checkpoint to AuthorizeFresh.
    let config: Value = serde_json::from_str(&h.f.config).unwrap();
    let storage_key = config["storageKey"].as_str().unwrap().to_owned();
    let descriptor: Value = serde_json::from_str(
        &open_local(
            decode_base64(
                fs::read_to_string(h.f.root.join("held").join(format!("{}.age", h.f.id))).unwrap(),
            )
            .unwrap(),
            storage_key.clone(),
        )
        .unwrap(),
    )
    .unwrap();
    let current_job: Value = serde_json::from_str(
        &open_local(
            decode_base64(fs::read_to_string(h.f.dir().join("job.age")).unwrap()).unwrap(),
            storage_key,
        )
        .unwrap(),
    )
    .unwrap();
    replace_phase(
        &h.f,
        serde_json::json!({"stage": "publish", "descriptor": descriptor, "finalized": true}),
        current_job["createdAt"].as_u64().unwrap(),
    );
    h.faults.cancel_application.store(true, Ordering::SeqCst);
    let before = h.routes.lock().unwrap().len();
    assert_eq!(h.f.advance()["stage"], "continue");
    assert_eq!(
        &h.routes.lock().unwrap()[before..],
        [
            "/api/trpc/mls.prepare",
            "/api/trpc/mls.publishApplication",
            "/api/trpc/mls.beginSend",
        ]
    );
    h.complete_upload();
    assert_eq!(h.appended.lock().unwrap().len(), 1);
    let attempts = h.applications.lock().unwrap();
    assert_eq!(attempts.len(), 2);
    assert_ne!(attempts[0]["ciphertext"], attempts[1]["ciphertext"]);
    h.verify_at_peer(
        attempts[0]["ciphertext"].as_str().unwrap(),
        b"second private media",
    );
}

#[test]
fn foreground_receive_settles_application_after_pending_send_job_expires() {
    let mut h = established_peer();
    h.next_send();
    h.faults.lose_application.store(true, Ordering::SeqCst);
    let before = h.routes.lock().unwrap().len();
    assert_eq!(h.f.advance()["stage"], "paused");
    h.snapshot_ciphertext();
    assert_eq!(
        &h.routes.lock().unwrap()[before..],
        ["/api/trpc/mls.prepare", "/api/trpc/mls.publishApplication"]
    );
    let config: Value = serde_json::from_str(&h.f.config).unwrap();
    let job: Value = serde_json::from_str(
        &open_local(
            decode_base64(fs::read_to_string(h.f.dir().join("job.age")).unwrap()).unwrap(),
            config["storageKey"].as_str().unwrap().into(),
        )
        .unwrap(),
    )
    .unwrap();
    replace_phase(&h.f, job["phase"].clone(), 0);
    assert_eq!(h.f.advance()["stage"], "failed");
    assert!(!h.f.dir().join("ciphertext.age").exists());
    acknowledge_send_job(h.f.config.clone(), h.f.id.clone()).unwrap();
    assert!(!h.f.dir().exists());
    let before = h.routes.lock().unwrap().len();
    h.sync();
    assert_eq!(
        &h.routes.lock().unwrap()[before..],
        [
            "/api/trpc/mls.publishApplication",
            "/api/trpc/mls.sync",
            "/api/trpc/mls.retainedMessages",
        ]
    );
    let attempts = h.applications.lock().unwrap();
    assert_eq!(attempts.len(), 2);
    assert_eq!(attempts[0], attempts[1]);
    assert_eq!(h.appended.lock().unwrap().len(), 1);
    h.verify_at_peer(
        attempts[0]["ciphertext"].as_str().unwrap(),
        b"second private media",
    );
}

fn jobs(h: &SendHarness) -> Value {
    serde_json::from_str(&list_send_jobs(h.f.config.clone()).unwrap()).unwrap()
}

#[test]
fn friends_who_cannot_receive_are_skipped_by_one_shared_upload() {
    let h = SendHarness::partial();
    h.prepare(b"private media");
    assert_eq!(h.f.advance()["stage"], "continue");
    {
        let published = h.appended.lock().unwrap();
        assert_eq!(published.len(), 1, "only bob is sealed");
        let copies = published[0]["receiptCopies"].as_array().unwrap();
        assert_eq!(copies.len(), 1, "only the sender has a History key");
        assert_eq!(copies[0]["deviceId"], h.f.device);
        let ciphertext = copies[0]["ciphertext"].as_str().unwrap();
        assert_eq!(decode_base64(ciphertext.into()).unwrap().len(), 1201);
    }
    let upload = h.f.advance();
    assert_eq!(upload["stage"], "upload");
    fs::copy(
        upload["transfer"]["file"].as_str().unwrap(),
        h.f.root.join(format!("verification-{}.age", h.f.id)),
    )
    .unwrap();
    complete_send_upload(h.f.config.clone(), h.f.id.clone(), true).unwrap();
    assert_eq!(h.f.advance()["stage"], "confirm");
    h.delivered.store(true, Ordering::SeqCst);
    assert_eq!(h.f.advance()["stage"], "continue");
    assert_eq!(h.f.advance()["stage"], "sent");
    let listed = jobs(&h);
    assert_eq!(listed[0]["status"], "sent");
    assert_eq!(listed[0]["delivered"], serde_json::json!(["bob"]));
    h.verify_first_at_peer(b"private media");
}

#[test]
fn a_send_with_no_ready_friend_fails_without_uploading() {
    let mut h = SendHarness::partial();
    h.f.recipients = vec!["carol".into()];
    h.prepare(b"private media");
    assert_eq!(h.f.advance()["stage"], "failed");
    assert!(h.appended.lock().unwrap().is_empty());
    assert!(
        !h.routes
            .lock()
            .unwrap()
            .contains(&"/api/uploadthing".to_owned())
    );
    assert!(!h.f.dir().join("ciphertext.age").exists());
    let listed = jobs(&h);
    assert_eq!(listed[0]["status"], "failed");
    assert_eq!(listed[0]["reason"], "recipient_update_required");
    assert_eq!(listed[0]["delivered"], serde_json::json!([]));
}

#[test]
fn a_published_send_keeps_its_key_for_recipients_newer_devices() {
    let h = established_peer();
    let held = h.f.root.join("held").join(format!("{}.age", h.f.id));
    assert!(held.exists());
    let config: Value = serde_json::from_str(&h.f.config).unwrap();
    let descriptor: Value = serde_json::from_str(
        &open_local(
            decode_base64(fs::read_to_string(held).unwrap()).unwrap(),
            config["storageKey"].as_str().unwrap().into(),
        )
        .unwrap(),
    )
    .unwrap();
    assert_eq!(descriptor["messageId"], h.f.id);
}

#[test]
fn cnsa_sends_use_post_quantum_attachments_and_older_sends_rewrap_to_x25519() {
    let cnsa = SendHarness::cnsa();
    cnsa.prepare(b"cnsa photo bytes");
    assert_eq!(cnsa.f.advance()["stage"], "continue");
    assert!(
        !cnsa.f.dir().join("ciphertext.legacy.age").exists(),
        "all-CNSA sends upload the PQ ciphertext directly"
    );
    cnsa.complete_upload();
    let cnsa_key = cnsa.verify_first_at_peer(b"cnsa photo bytes");
    assert!(
        cnsa_key.starts_with("AGE-SECRET-KEY-PQ-1"),
        "expected PQ attachment key, got {cnsa_key}"
    );

    let legacy = SendHarness::new(Recipient::Peer, Capabilities::Applications);
    legacy.prepare(b"compat photo bytes");
    assert_eq!(legacy.f.advance()["stage"], "continue");
    assert!(
        legacy.f.dir().join("ciphertext.legacy.age").exists(),
        "older conversations rewrap to X25519 for compatibility"
    );
    legacy.complete_upload();
    let legacy_key = legacy.verify_first_at_peer(b"compat photo bytes");
    assert!(
        legacy_key.starts_with("AGE-SECRET-KEY-1"),
        "expected legacy X25519 attachment key, got {legacy_key}"
    );
}

#[test]
fn corrupted_conversation_recovers_only_that_conversation_and_preserves_other_state() {
    let mut h = established_peer();
    let other_conversation = new_id();
    let other_state =
        h.f.root
            .join("conversations")
            .join(format!("{other_conversation}.age"));
    fs::write(&other_state, b"unrelated-conversation-state").unwrap();
    // Enqueue a real unrelated send job to prove it stays intact across recovery.
    let other_job_id = new_id();
    enqueue_send_job(
        h.f.config.clone(),
        serde_json::json!({
            "id": other_job_id,
            "deviceId": h.f.device,
            "source": h.f.root.join("capture"),
            "kind": "photo",
            "recipients": ["carol"],
            "groupId": null,
        })
        .to_string(),
    )
    .unwrap();
    let other_job = h.f.root.join("sends").join(&other_job_id).join("job.age");
    let other_job_before = fs::read(&other_job).unwrap();
    let identity_before = fs::read(h.f.root.join("identity.age")).unwrap();

    // Corrupt only the target conversation state file.
    let broken_state =
        h.f.root
            .join("conversations")
            .join(format!("{}.age", h.conversation));
    fs::write(&broken_state, b"corrupted-snapshot-bytes").unwrap();

    // A new send detects single-conversation corruption, replaces only that
    // conversation on the server, removes only the broken file, and succeeds.
    h.f.id = new_id();
    h.delivered.store(false, Ordering::SeqCst);
    h.prepare(b"recovered media");
    assert_eq!(h.f.advance()["stage"], "continue");
    assert!(
        h.routes
            .lock()
            .unwrap()
            .contains(&"/api/trpc/mls.replaceConversation".to_owned()),
        "expected targeted conversation replacement"
    );
    assert!(!broken_state.exists(), "corrupt state file must be removed");
    assert_eq!(
        fs::read(&other_state).unwrap(),
        b"unrelated-conversation-state"
    );
    assert_eq!(fs::read(&other_job).unwrap(), other_job_before);
    assert_eq!(
        fs::read(h.f.root.join("identity.age")).unwrap(),
        identity_before
    );
    assert!(
        jobs(&h)
            .as_array()
            .unwrap()
            .iter()
            .any(|job| job["id"] == other_job_id),
        "unrelated queued job must remain listed and intact"
    );
    fs::remove_dir_all(h.f.root.join("sends").join(&other_job_id)).unwrap();
    h.complete_upload();
}

#[test]
fn damaged_device_identity_never_triggers_single_conversation_recovery() {
    let mut h = established_peer();
    let conv_state =
        h.f.root
            .join("conversations")
            .join(format!("{}.age", h.conversation));
    fs::write(&conv_state, b"corrupted-snapshot-bytes").unwrap();
    fs::write(h.f.root.join("identity.age"), b"corrupted-identity").unwrap();

    h.f.id = new_id();
    h.delivered.store(false, Ordering::SeqCst);
    h.prepare(b"media");
    assert_eq!(h.f.advance()["stage"], "paused");
    assert!(
        !h.routes
            .lock()
            .unwrap()
            .contains(&"/api/trpc/mls.replaceConversation".to_owned()),
        "device-level identity corruption must fail closed without replacing conversations"
    );
    assert!(
        conv_state.exists(),
        "conversation file must not be deleted when device identity is unreadable"
    );
}
