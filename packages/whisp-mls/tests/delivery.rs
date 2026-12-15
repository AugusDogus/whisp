use whisp_mls::{
    MlsCiphersuite, MlsClient, OpenedState, ReceivedMessage, decrypt_attachment,
    decrypt_attachment_bytes, decrypt_attachment_reader_sync, encrypt_attachment,
    generate_storage_key, write_disposable_private_file, write_private_files,
};

#[test]
fn offline_delivery_survives_restart_and_verifies_device_binding() {
    let storage_key = generate_storage_key();
    let receiver = MlsClient::new("receiver-device".into()).unwrap();
    let key_package = receiver.key_package().unwrap();
    let snapshot = receiver.export_state(storage_key.clone()).unwrap();
    drop(receiver);
    let sender = MlsClient::new("sender-device".into()).unwrap();
    let sender_key = sender.signature_key().unwrap();
    let sender_snapshot = sender.export_state(storage_key.clone()).unwrap();
    let sender = MlsClient::restore_state(sender_snapshot, storage_key.clone()).unwrap();
    assert_eq!(sender_key, sender.signature_key().unwrap());
    sender.create_group(b"message:receiver".to_vec()).unwrap();
    let welcome = sender.add_member(key_package).unwrap().welcome;
    let encrypted = sender
        .encrypt(b"private attachment descriptor".to_vec())
        .unwrap();
    drop(sender);
    let receiver = MlsClient::restore_state(snapshot.clone(), storage_key.clone()).unwrap();
    receiver.join_group(welcome).unwrap();
    assert_eq!(receiver.group_id().unwrap(), b"message:receiver");
    assert!(
        receiver
            .members()
            .unwrap()
            .iter()
            .any(|m| m.device_id == "sender-device" && m.signature_key == sender_key)
    );
    assert_eq!(
        receiver.process(encrypted).unwrap(),
        ReceivedMessage::Application {
            sender: "sender-device".into(),
            plaintext: b"private attachment descriptor".to_vec()
        }
    );
    assert!(MlsClient::restore_state(snapshot.clone(), generate_storage_key()).is_err());
    let mut corrupt = snapshot;
    let last = corrupt.len() - 1;
    corrupt[last] ^= 1;
    assert!(MlsClient::restore_state(corrupt, storage_key).is_err());
}

#[tokio::test]
async fn media_roundtrip_rejects_wrong_keys_tampering_and_truncation_without_publishing_plaintext()
{
    let directory = std::env::temp_dir().join(format!("whisp-test-{}", uuid::Uuid::new_v4()));
    std::fs::create_dir(&directory).unwrap();
    let path = |name: &str| directory.join(name).to_str().unwrap().to_string();
    let payload: Vec<u8> = (0..200_000).map(|i| (i % 251) as u8).collect();
    std::fs::write(path("input"), &payload).unwrap();
    let key = encrypt_attachment(path("input"), path("encrypted"))
        .await
        .unwrap();
    decrypt_attachment(path("encrypted"), path("opened"), key.clone())
        .await
        .unwrap();
    assert_eq!(std::fs::read(path("opened")).unwrap(), payload);
    assert!(
        decrypt_attachment(path("encrypted"), path("wrong"), generate_storage_key())
            .await
            .is_err()
    );
    assert!(!std::path::Path::new(&path("wrong")).exists());
    let bytes = std::fs::read(path("encrypted")).unwrap();
    for (name, cut) in [("truncated", bytes.len() - 1), ("chunk-boundary", 65536)] {
        std::fs::write(path(name), &bytes[..cut]).unwrap();
        assert!(
            decrypt_attachment(path(name), path("rejected"), key.clone())
                .await
                .is_err()
        );
        assert!(!std::path::Path::new(&path("rejected")).exists());
        assert!(!std::path::Path::new(&path("rejected.partial")).exists());
    }
    let mut corrupt = bytes;
    corrupt[70_000] ^= 1;
    std::fs::write(path("tampered"), corrupt).unwrap();
    assert!(
        decrypt_attachment(path("tampered"), path("rejected"), key)
            .await
            .is_err()
    );
    assert!(!std::path::Path::new(&path("rejected")).exists());
    std::fs::remove_dir_all(directory).unwrap();
}

#[tokio::test]
async fn in_memory_ciphertext_decrypts_like_a_file_and_rejects_the_same_damage() {
    let directory = std::env::temp_dir().join(format!("whisp-test-{}", uuid::Uuid::new_v4()));
    std::fs::create_dir(&directory).unwrap();
    let path = |name: &str| directory.join(name).to_str().unwrap().to_string();
    let payload: Vec<u8> = (0..200_000).map(|i| (i % 251) as u8).collect();
    std::fs::write(path("input"), &payload).unwrap();
    let key = encrypt_attachment(path("input"), path("encrypted"))
        .await
        .unwrap();
    let bytes = std::fs::read(path("encrypted")).unwrap();
    decrypt_attachment_bytes(bytes.clone(), path("opened"), key.clone())
        .await
        .unwrap();
    assert_eq!(std::fs::read(path("opened")).unwrap(), payload);
    // The output must be new, like file decryption.
    assert!(
        decrypt_attachment_bytes(bytes.clone(), path("opened"), key.clone())
            .await
            .is_err()
    );
    assert!(
        decrypt_attachment_bytes(bytes.clone(), path("wrong"), generate_storage_key())
            .await
            .is_err()
    );
    let mut corrupt = bytes.clone();
    corrupt[70_000] ^= 1;
    for (name, input) in [
        ("truncated", bytes[..bytes.len() - 1].to_vec()),
        ("chunk-boundary", bytes[..65536].to_vec()),
        ("tampered", corrupt),
    ] {
        assert!(
            decrypt_attachment_bytes(input, path(name), key.clone())
                .await
                .is_err(),
            "{name} ciphertext must be rejected"
        );
        assert!(!std::path::Path::new(&path(name)).exists());
        assert!(!std::path::Path::new(&format!("{}.partial", path(name))).exists());
    }
    assert!(!std::path::Path::new(&path("wrong")).exists());
    std::fs::remove_dir_all(directory).unwrap();
}

#[test]
fn batched_private_files_replace_atomically_and_leave_no_temporaries() {
    let directory = std::env::temp_dir().join(format!("whisp-test-{}", uuid::Uuid::new_v4()));
    std::fs::create_dir(&directory).unwrap();
    let path = |name: &str| directory.join(name).to_str().unwrap().to_string();
    std::fs::write(path("b"), "old").unwrap();
    write_private_files(vec![
        (path("a"), "first".into()),
        (path("b"), "second".into()),
    ])
    .unwrap();
    assert_eq!(std::fs::read_to_string(path("a")).unwrap(), "first");
    assert_eq!(std::fs::read_to_string(path("b")).unwrap(), "second");
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let mode = std::fs::metadata(path("a")).unwrap().permissions().mode();
        assert_eq!(mode & 0o777, 0o600);
    }
    // A failing entry keeps earlier files and removes its own temporary copy.
    let missing = directory
        .join("missing")
        .join("c")
        .to_str()
        .unwrap()
        .to_string();
    assert!(write_private_files(vec![(path("d"), "kept".into()), (missing, "x".into())]).is_err());
    assert_eq!(std::fs::read_to_string(path("d")).unwrap(), "kept");
    let names: Vec<String> = std::fs::read_dir(&directory)
        .unwrap()
        .map(|entry| entry.unwrap().file_name().to_string_lossy().into_owned())
        .collect();
    assert!(
        names.iter().all(|name| !name.ends_with(".tmp")),
        "{names:?}"
    );
    std::fs::remove_dir_all(directory).unwrap();
}

#[test]
fn clients_restored_from_one_opened_state_are_independent() {
    let key = generate_storage_key();
    let device = MlsClient::new("device".into()).unwrap();
    let sealed = device.export_state(key.clone()).unwrap();
    let opened = OpenedState::open(&sealed, &key).unwrap();
    let first = opened.restore().unwrap();
    let second = opened.restore().unwrap();
    assert_eq!(
        first.signature_key().unwrap(),
        device.signature_key().unwrap()
    );
    let first_package = first.key_package_for(MlsCiphersuite::Classical).unwrap();
    second.key_package_for(MlsCiphersuite::Classical).unwrap();
    let second_state = second.export_state(key.clone()).unwrap();
    // Only the client that generated a KeyPackage can join with it.
    let creator = MlsClient::new("creator".into()).unwrap();
    creator.create_group(b"group".to_vec()).unwrap();
    let welcome = creator.add_member(first_package).unwrap().welcome;
    let other = OpenedState::open(&second_state, &key)
        .unwrap()
        .restore()
        .unwrap();
    assert!(other.join_group(welcome.clone()).is_err());
    first.join_group(welcome).unwrap();
    assert!(OpenedState::open(&sealed, &generate_storage_key()).is_err());
}

#[test]
fn persistent_group_restores_ratchets_and_rotates_epochs_across_sends() {
    let key = generate_storage_key();
    let alice = MlsClient::new("alice".into()).unwrap();
    let bob = MlsClient::new("bob".into()).unwrap();
    alice
        .create_group(b"persistent-conversation".to_vec())
        .unwrap();
    bob.join_group(
        alice
            .add_member(bob.key_package().unwrap())
            .unwrap()
            .welcome,
    )
    .unwrap();
    let first = alice.encrypt(b"first whisp".to_vec()).unwrap();
    bob.process(first.clone()).unwrap();
    let alice_state = alice.export_state(key.clone()).unwrap();
    let bob_state = bob.export_state(key.clone()).unwrap();
    drop(alice);
    drop(bob);
    let alice = MlsClient::restore_state(alice_state, key.clone()).unwrap();
    let bob = MlsClient::restore_state(bob_state, key).unwrap();
    assert!(bob.process(first).is_err());
    bob.process(alice.update_keys().unwrap()).unwrap();
    assert_eq!(
        bob.process(alice.encrypt(b"second whisp".to_vec()).unwrap())
            .unwrap(),
        ReceivedMessage::Application {
            sender: "alice".into(),
            plaintext: b"second whisp".to_vec()
        }
    );
    alice.process(bob.update_keys().unwrap()).unwrap();
    assert_eq!(
        alice
            .process(bob.encrypt(b"reply".to_vec()).unwrap())
            .unwrap(),
        ReceivedMessage::Application {
            sender: "bob".into(),
            plaintext: b"reply".to_vec()
        }
    );
    assert_eq!(alice.group_id().unwrap(), bob.group_id().unwrap());
}

#[tokio::test]
async fn real_media_keys_travel_through_a_persistent_group_across_restarts() {
    let directory = std::env::temp_dir().join(format!("whisp-e2e-{}", uuid::Uuid::new_v4()));
    std::fs::create_dir(&directory).unwrap();
    let path = |name: &str| directory.join(name).to_str().unwrap().to_string();
    let storage = generate_storage_key();
    let alice = MlsClient::new("alice-device".into()).unwrap();
    let bob = MlsClient::new("bob-device".into()).unwrap();
    alice
        .create_group(b"existing-direct-conversation".to_vec())
        .unwrap();
    bob.join_group(
        alice
            .add_member(bob.key_package().unwrap())
            .unwrap()
            .welcome,
    )
    .unwrap();
    let mut sender_state = alice.export_state(storage.clone()).unwrap();
    let mut receiver_state = bob.export_state(storage.clone()).unwrap();
    drop(alice);
    drop(bob);
    for sequence in 0..3 {
        let sender = MlsClient::restore_state(sender_state, storage.clone()).unwrap();
        let receiver = MlsClient::restore_state(receiver_state, storage.clone()).unwrap();
        let content = format!("private media payload {sequence}").repeat(20_000);
        std::fs::write(path("source"), content.as_bytes()).unwrap();
        let encrypted_path = path(&format!("encrypted-{sequence}"));
        let media_key = encrypt_attachment(path("source"), encrypted_path.clone())
            .await
            .unwrap();
        let descriptor =
            serde_json::json!({ "messageId": sequence, "key": media_key, "mimeType": "video/mp4" });
        receiver.process(sender.update_keys().unwrap()).unwrap();
        let wire = sender
            .encrypt(serde_json::to_vec(&descriptor).unwrap())
            .unwrap();
        let ReceivedMessage::Application {
            plaintext,
            sender: authenticated,
        } = receiver.process(wire).unwrap()
        else {
            panic!("Expected application data");
        };
        assert_eq!(authenticated, "alice-device");
        let opened: serde_json::Value = serde_json::from_slice(&plaintext).unwrap();
        decrypt_attachment(
            encrypted_path,
            path(&format!("opened-{sequence}")),
            opened["key"].as_str().unwrap().to_string(),
        )
        .await
        .unwrap();
        assert_eq!(
            std::fs::read_to_string(path(&format!("opened-{sequence}"))).unwrap(),
            content
        );
        assert_eq!(
            receiver.group_id().unwrap(),
            b"existing-direct-conversation"
        );
        sender_state = sender.export_state(storage.clone()).unwrap();
        receiver_state = receiver.export_state(storage.clone()).unwrap();
    }
    std::fs::remove_dir_all(directory).unwrap();
}

#[test]
fn one_membership_commit_adds_multiple_devices_to_the_same_epoch() {
    let alice = MlsClient::new("alice".into()).unwrap();
    let bob = MlsClient::new("bob-phone".into()).unwrap();
    let laptop = MlsClient::new("bob-laptop".into()).unwrap();
    alice.create_group(b"one-conversation".to_vec()).unwrap();
    let invitation = alice
        .add_members(vec![
            bob.key_package().unwrap(),
            laptop.key_package().unwrap(),
        ])
        .unwrap();
    bob.join_group(invitation.welcome.clone()).unwrap();
    laptop.join_group(invitation.welcome).unwrap();
    let ciphertext = alice.encrypt(b"same whisp".to_vec()).unwrap();
    assert_eq!(
        bob.process(ciphertext.clone()).unwrap(),
        laptop.process(ciphertext).unwrap()
    );
    let removal = alice.remove_member("bob-laptop".into()).unwrap();
    bob.process(removal).unwrap();
    let next = alice.encrypt(b"next whisp".to_vec()).unwrap();
    assert!(laptop.process(next.clone()).is_err());
    assert!(bob.process(next).is_ok());
}

#[test]
fn self_conversation_rotates_with_one_device_and_can_add_another_after_restart() {
    let storage = generate_storage_key();
    let phone = MlsClient::new("self-phone".into()).unwrap();
    phone.create_group(b"self-conversation".to_vec()).unwrap();
    phone.update_keys().unwrap();
    phone.encrypt(b"first self whisp".to_vec()).unwrap();
    let snapshot = phone.export_state(storage.clone()).unwrap();
    drop(phone);
    let phone = MlsClient::restore_state(snapshot, storage).unwrap();
    let tablet = MlsClient::new("self-tablet".into()).unwrap();
    tablet
        .join_group(
            phone
                .add_member(tablet.key_package().unwrap())
                .unwrap()
                .welcome,
        )
        .unwrap();
    tablet.process(phone.update_keys().unwrap()).unwrap();
    assert_eq!(
        tablet
            .process(phone.encrypt(b"next self whisp".to_vec()).unwrap())
            .unwrap(),
        ReceivedMessage::Application {
            sender: "self-phone".into(),
            plaintext: b"next self whisp".to_vec(),
        }
    );
}

/// Yields `bytes` in small reads, then fails with `error` instead of ending,
/// like a download that drops mid-body.
struct Dribble {
    bytes: Vec<u8>,
    at: usize,
    error: bool,
}

impl std::io::Read for Dribble {
    fn read(&mut self, buf: &mut [u8]) -> std::io::Result<usize> {
        if self.at == self.bytes.len() {
            return if self.error {
                Err(std::io::Error::other("connection reset"))
            } else {
                Ok(0)
            };
        }
        let n = buf.len().min(1500).min(self.bytes.len() - self.at);
        buf[..n].copy_from_slice(&self.bytes[self.at..self.at + n]);
        self.at += n;
        Ok(n)
    }
}

#[tokio::test]
async fn streamed_ciphertext_decrypts_like_a_file_and_a_failed_stream_publishes_nothing() {
    let directory = std::env::temp_dir().join(format!("whisp-test-{}", uuid::Uuid::new_v4()));
    std::fs::create_dir(&directory).unwrap();
    let path = |name: &str| directory.join(name).to_str().unwrap().to_string();
    let payload: Vec<u8> = (0..200_000).map(|i| (i % 251) as u8).collect();
    std::fs::write(path("input"), &payload).unwrap();
    let key = encrypt_attachment(path("input"), path("encrypted"))
        .await
        .unwrap();
    let bytes = std::fs::read(path("encrypted")).unwrap();
    let stream = |bytes: Vec<u8>, error| Dribble {
        bytes,
        at: 0,
        error,
    };
    decrypt_attachment_reader_sync(stream(bytes.clone(), false), path("opened"), key.clone())
        .unwrap();
    assert_eq!(std::fs::read(path("opened")).unwrap(), payload);
    let mut corrupt = bytes.clone();
    corrupt[70_000] ^= 1;
    for (name, input, error) in [
        ("dropped-after-all-bytes", bytes.clone(), true),
        ("dropped-mid-chunk", bytes[..100_000].to_vec(), true),
        ("truncated", bytes[..bytes.len() - 1].to_vec(), false),
        ("tampered", corrupt, false),
    ] {
        assert!(
            decrypt_attachment_reader_sync(stream(input, error), path(name), key.clone()).is_err(),
            "{name} stream must be rejected"
        );
        assert!(!std::path::Path::new(&path(name)).exists());
        assert!(!std::path::Path::new(&format!("{}.partial", path(name))).exists());
    }
    std::fs::remove_dir_all(directory).unwrap();
}

#[test]
fn disposable_private_files_replace_atomically_and_privately() {
    let directory = std::env::temp_dir().join(format!("whisp-test-{}", uuid::Uuid::new_v4()));
    std::fs::create_dir(&directory).unwrap();
    let path = directory.join("cache").to_str().unwrap().to_string();
    std::fs::write(&path, "old").unwrap();
    write_disposable_private_file(path.clone(), "new".into()).unwrap();
    assert_eq!(std::fs::read_to_string(&path).unwrap(), "new");
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let mode = std::fs::metadata(&path).unwrap().permissions().mode();
        assert_eq!(mode & 0o777, 0o600);
    }
    assert_eq!(
        std::fs::read_dir(&directory).unwrap().count(),
        1,
        "no temporaries"
    );
    let missing = directory.join("missing").join("cache");
    assert!(write_disposable_private_file(missing.to_str().unwrap().into(), "x".into()).is_err());
    std::fs::remove_dir_all(directory).unwrap();
}
