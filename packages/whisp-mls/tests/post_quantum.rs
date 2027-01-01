use serde_json::Value;
use whisp_mls::{
    MlsCiphersuite, MlsClient, MlsError, ReceivedMessage, decode_base64, generate_storage_key,
};

const CNSA: MlsCiphersuite = MlsCiphersuite::Cnsa;
const PQ: MlsCiphersuite = MlsCiphersuite::PostQuantum;
const CLASSICAL: MlsCiphersuite = MlsCiphersuite::Classical;

fn application(sender: &str, plaintext: &[u8]) -> ReceivedMessage {
    ReceivedMessage::Application {
        sender: sender.into(),
        plaintext: plaintext.to_vec(),
    }
}

/// MLSMessage(KeyPackage) puts the KeyPackage cipher_suite at bytes 6..8.
fn key_package_codepoint(bytes: &[u8]) -> u16 {
    assert_eq!(&bytes[..6], &[0, 1, 0, 5, 0, 1]);
    u16::from_be_bytes([bytes[6], bytes[7]])
}

#[test]
fn a_joined_member_can_invite_a_replacement_phone() -> Result<(), MlsError> {
    for suite in [CLASSICAL, PQ, CNSA] {
        let original = MlsClient::new("original".into())?;
        let friend = MlsClient::new("friend".into())?;
        let phone = MlsClient::new("replacement".into())?;
        original.create_group_with(b"existing".to_vec(), suite)?;
        friend.join_group(original.add_member(friend.key_package_for(suite)?)?.welcome)?;
        let invite = friend.add_member(phone.key_package_for(suite)?)?;
        phone.join_group(invite.welcome)?;
        phone.process(friend.update_keys()?)?;
        assert_eq!(
            phone.process(friend.encrypt(b"new whisp".to_vec())?)?,
            application("friend", b"new whisp")
        );
    }
    Ok(())
}

#[test]
fn a_pre_upgrade_joiner_can_invite_another_device() -> Result<(), MlsError> {
    let fixture = fixture();
    let key = fixture["storageKey"].as_str().unwrap().to_owned();
    let bob = MlsClient::restore_state(fixture_bytes(&fixture, "bobJoined"), key)?;
    let phone = MlsClient::new("new-phone".into())?;
    phone.join_group(bob.add_member(phone.key_package()?)?.welcome)?;
    assert_eq!(
        phone.process(bob.encrypt(b"new whisp".to_vec())?)?,
        application("bob-device", b"new whisp")
    );
    Ok(())
}

#[test]
fn post_quantum_group_creates_adds_sends_receives_and_removes() -> Result<(), MlsError> {
    let alice = MlsClient::new("alice".into())?;
    let bob = MlsClient::new("bob".into())?;
    let carol = MlsClient::new("carol".into())?;
    alice.create_group_with(b"pq-conversation".to_vec(), PQ)?;
    assert_eq!(alice.ciphersuite()?, PQ);
    let package = bob.key_package_for(PQ)?;
    assert_eq!(key_package_codepoint(&package), PQ.codepoint());
    bob.join_group(alice.add_member(package)?.welcome)?;
    assert_eq!(bob.ciphersuite()?, PQ);

    let ciphertext = alice.encrypt(b"post-quantum whisp".to_vec())?;
    assert_eq!(
        bob.process(ciphertext)?,
        application("alice", b"post-quantum whisp")
    );
    assert_eq!(
        alice.process(bob.encrypt(b"reply".to_vec())?)?,
        application("bob", b"reply")
    );

    let invitation = alice.add_member(carol.key_package_for(PQ)?)?;
    assert!(matches!(
        bob.process(invitation.commit)?,
        ReceivedMessage::GroupUpdated { .. }
    ));
    carol.join_group(invitation.welcome)?;
    let update = alice.update_keys()?;
    bob.process(update.clone())?;
    carol.process(update)?;
    let removal = alice.remove_member("carol".into())?;
    bob.process(removal.clone())?;
    let after = alice.encrypt(b"after removal".to_vec())?;
    assert!(carol.process(after.clone()).is_err());
    assert_eq!(bob.process(after)?, application("alice", b"after removal"));
    assert_eq!(carol.process(removal)?, ReceivedMessage::Removed);
    Ok(())
}

#[test]
fn suites_never_mix_inside_a_group() -> Result<(), MlsError> {
    let pq = MlsClient::new("pq".into())?;
    let classical = MlsClient::new("classical".into())?;
    let peer = MlsClient::new("peer".into())?;
    pq.create_group_with(b"pq".to_vec(), PQ)?;
    classical.create_group(b"classical".to_vec())?;
    assert_eq!(classical.ciphersuite()?, CLASSICAL);
    assert!(matches!(
        pq.add_member(peer.key_package()?),
        Err(MlsError::InvalidInput { .. })
    ));
    assert!(matches!(
        classical.add_member(peer.key_package_for(PQ)?),
        Err(MlsError::InvalidInput { .. })
    ));
    // A rejected KeyPackage leaves both groups usable.
    pq.add_member(peer.key_package_for(PQ)?)?;
    classical.add_member(peer.key_package_for(CLASSICAL)?)?;
    assert!(matches!(
        MlsClient::new("unjoined".into())?.ciphersuite(),
        Err(MlsError::NotJoined)
    ));
    Ok(())
}

fn fixture() -> Value {
    serde_json::from_str(include_str!("fixtures/classical-state-v1.json")).unwrap()
}

fn fixture_bytes(fixture: &Value, name: &str) -> Vec<u8> {
    decode_base64(fixture[name].as_str().unwrap().into()).unwrap()
}

#[test]
fn classical_key_packages_keep_the_pre_post_quantum_layout() -> Result<(), MlsError> {
    let client = MlsClient::new("carol-device".into())?;
    let legacy = client.key_package()?;
    let explicit = client.key_package_for(CLASSICAL)?;
    let pq = client.key_package_for(PQ)?;
    // Same credential length as the pre-PQ fixture: identical capabilities and
    // structure; only fresh keys differ.
    let expected = fixture()["keyPackageLength"].as_u64().unwrap() as usize;
    assert_eq!(legacy.len(), expected);
    assert_eq!(explicit.len(), expected);
    assert_eq!(key_package_codepoint(&legacy), 1);
    assert_eq!(key_package_codepoint(&pq), 0x004F);
    assert!(pq.len() > legacy.len() + 1000);
    Ok(())
}

#[test]
fn classical_state_from_the_pre_post_quantum_build_stays_readable() -> Result<(), MlsError> {
    let fixture = fixture();
    let key: String = fixture["storageKey"].as_str().unwrap().into();
    let pending = b"pending classical whisp".to_vec();

    // A member with an unprocessed commit and application.
    let bob = MlsClient::restore_state(fixture_bytes(&fixture, "bobJoined"), key.clone())?;
    assert_eq!(bob.ciphersuite()?, CLASSICAL);
    assert!(matches!(
        bob.process(fixture_bytes(&fixture, "commit"))?,
        ReceivedMessage::GroupUpdated { .. }
    ));
    assert_eq!(
        bob.process(fixture_bytes(&fixture, "message"))?,
        application("alice-device", &pending)
    );

    // A device whose classical KeyPackage was claimed before it upgraded.
    let carol = MlsClient::restore_state(fixture_bytes(&fixture, "carolPending"), key.clone())?;
    carol.join_group(fixture_bytes(&fixture, "welcome"))?;
    assert_eq!(
        carol.process(fixture_bytes(&fixture, "message"))?,
        application("alice-device", &pending)
    );

    // The sender keeps sending classically after upgrading.
    let alice = MlsClient::restore_state(fixture_bytes(&fixture, "aliceAfter"), key)?;
    let next = alice.encrypt(b"still classical".to_vec())?;
    assert_eq!(
        bob.process(next.clone())?,
        application("alice-device", b"still classical")
    );
    assert_eq!(
        carol.process(next)?,
        application("alice-device", b"still classical")
    );
    Ok(())
}

#[test]
fn upgraded_devices_run_a_post_quantum_replacement_beside_retained_classical_state()
-> Result<(), MlsError> {
    let key = generate_storage_key();
    // One identity per device; each conversation restores its own copy.
    let alice_identity = MlsClient::new("alice".into())?.export_state(key.clone())?;
    let bob_identity = MlsClient::new("bob".into())?.export_state(key.clone())?;
    let open = |snapshot: &Vec<u8>| MlsClient::restore_state(snapshot.clone(), key.clone());

    let alice_classical = open(&alice_identity)?;
    let bob_classical = open(&bob_identity)?;
    alice_classical.create_group(b"classical".to_vec())?;
    bob_classical.join_group(
        alice_classical
            .add_member(bob_classical.key_package()?)?
            .welcome,
    )?;
    let retained = alice_classical.encrypt(b"sent before the upgrade".to_vec())?;
    let bob_retained = bob_classical.export_state(key.clone())?;

    let alice_pq = open(&alice_identity)?;
    let bob_pq = open(&bob_identity)?;
    alice_pq.create_group_with(b"post-quantum".to_vec(), PQ)?;
    bob_pq.join_group(alice_pq.add_member(bob_pq.key_package_for(PQ)?)?.welcome)?;
    assert_eq!(
        bob_pq.process(alice_pq.encrypt(b"after the upgrade".to_vec())?)?,
        application("alice", b"after the upgrade")
    );
    // The same Ed25519 identity authenticates both suites.
    assert_eq!(
        alice_pq
            .members()?
            .iter()
            .map(|m| &m.signature_key)
            .collect::<Vec<_>>(),
        alice_classical
            .members()?
            .iter()
            .map(|m| &m.signature_key)
            .collect::<Vec<_>>()
    );
    // Retained classical deliveries still open after the replacement exists.
    let bob_classical = MlsClient::restore_state(bob_retained, key)?;
    assert_eq!(
        bob_classical.process(retained)?,
        application("alice", b"sent before the upgrade")
    );
    Ok(())
}

#[test]
fn post_quantum_last_resort_key_joins_several_pq_groups_and_only_pq_groups() -> Result<(), MlsError>
{
    let storage = generate_storage_key();
    let bob = MlsClient::new("bob".into())?;
    let package = bob.last_resort_key_package_for(PQ)?;
    assert_eq!(key_package_codepoint(&package), PQ.codepoint());
    assert_eq!(
        key_package_codepoint(&bob.last_resort_key_package()?),
        CLASSICAL.codepoint()
    );
    let saved = bob.export_state(storage.clone())?;
    for (name, group) in [("alice", "first"), ("carol", "second")] {
        let sender = MlsClient::new(name.into())?;
        sender.create_group_with(group.as_bytes().to_vec(), PQ)?;
        let welcome = sender.add_member(package.clone())?.welcome;
        let joined = MlsClient::restore_state(saved.clone(), storage.clone())?;
        joined.join_group(welcome)?;
        assert_eq!(joined.ciphersuite()?, PQ);
        assert_eq!(
            joined.process(sender.encrypt(b"hello".to_vec())?)?,
            application(name, b"hello")
        );
    }
    let classical = MlsClient::new("dave".into())?;
    classical.create_group(b"classical".to_vec())?;
    assert!(classical.add_member(package).is_err());
    Ok(())
}

#[test]
fn cnsa_group_uses_mldsa87_keys_and_completes_full_lifecycle() -> Result<(), MlsError> {
    let alice = MlsClient::new("alice".into())?;
    let bob = MlsClient::new("bob".into())?;
    let carol = MlsClient::new("carol".into())?;
    assert_eq!(CNSA.codepoint(), 0x0906);
    assert_eq!(alice.pq_signature_key()?.unwrap().len(), 2592);

    alice.create_group_with(b"cnsa-conversation".to_vec(), CNSA)?;
    assert_eq!(alice.ciphersuite()?, CNSA);
    let package = bob.key_package_for(CNSA)?;
    assert_eq!(key_package_codepoint(&package), 0x0906);
    // X-Wing and classical KeyPackages are rejected by a CNSA group.
    assert!(matches!(
        alice.add_member(bob.key_package_for(PQ)?),
        Err(MlsError::InvalidInput { .. })
    ));
    assert!(matches!(
        alice.add_member(bob.key_package()?),
        Err(MlsError::InvalidInput { .. })
    ));
    bob.join_group(alice.add_member(package)?.welcome)?;
    assert_eq!(bob.ciphersuite()?, CNSA);
    assert_eq!(
        bob.members()?
            .iter()
            .find(|m| m.device_id == "alice")
            .unwrap()
            .signature_key,
        alice.pq_signature_key()?.unwrap()
    );

    assert_eq!(
        bob.process(alice.encrypt(b"cnsa whisp".to_vec())?)?,
        application("alice", b"cnsa whisp")
    );
    assert_eq!(
        alice.process(bob.encrypt(b"cnsa reply".to_vec())?)?,
        application("bob", b"cnsa reply")
    );

    let invitation = alice.add_member(carol.key_package_for(CNSA)?)?;
    assert!(matches!(
        bob.process(invitation.commit)?,
        ReceivedMessage::GroupUpdated { .. }
    ));
    carol.join_group(invitation.welcome)?;
    let update = alice.update_keys()?;
    bob.process(update.clone())?;
    carol.process(update)?;
    let removal = alice.remove_member("carol".into())?;
    bob.process(removal.clone())?;
    let after = alice.encrypt(b"after cnsa removal".to_vec())?;
    assert!(carol.process(after.clone()).is_err());
    assert_eq!(
        bob.process(after)?,
        application("alice", b"after cnsa removal")
    );
    assert_eq!(carol.process(removal)?, ReceivedMessage::Removed);
    Ok(())
}

#[test]
fn legacy_identity_gains_mldsa87_signer_without_changing_ed25519_key() -> Result<(), MlsError> {
    let fixture = fixture();
    let key: String = fixture["storageKey"].as_str().unwrap().into();
    let legacy = MlsClient::restore_state(fixture_bytes(&fixture, "aliceAfter"), key.clone())?;
    let original_ed25519 = legacy.signature_key()?;
    assert!(legacy.pq_signature_key()?.is_none());
    assert!(legacy.ensure_pq_signer()?);
    assert!(!legacy.ensure_pq_signer()?);
    let pq_key = legacy.pq_signature_key()?.unwrap();
    assert_eq!(pq_key.len(), 2592);
    assert_eq!(legacy.signature_key()?, original_ed25519);

    let roundtrip = MlsClient::restore_state(legacy.export_state(key.clone())?, key)?;
    assert_eq!(roundtrip.signature_key()?, original_ed25519);
    assert_eq!(roundtrip.pq_signature_key()?.unwrap(), pq_key);
    assert_eq!(
        key_package_codepoint(&roundtrip.key_package_for(CNSA)?),
        0x0906
    );
    Ok(())
}

#[test]
fn bulk_removal_emits_one_commit_and_large_cnsa_group_stays_bounded() -> Result<(), MlsError> {
    let creator = MlsClient::new("creator".into())?;
    creator.create_group_with(b"large-cnsa-group".to_vec(), CNSA)?;

    // Build a 25-device CNSA 2.0 group (ML-DSA-87 + ML-KEM-1024).
    let member_count = 24;
    let mut members = Vec::with_capacity(member_count);
    let mut packages = Vec::with_capacity(member_count);
    for i in 0..member_count {
        let client = MlsClient::new(format!("device-{i:02}"))?;
        packages.push(client.key_package_for(CNSA)?);
        members.push(client);
    }

    let invitation = creator.add_members(packages)?;
    for member in &members {
        member.join_group(invitation.welcome.clone())?;
    }
    assert_eq!(creator.members()?.len(), member_count + 1);

    // Verify encrypted messaging works across the full 25-device group.
    let before = creator.encrypt(b"hello all 25 devices".to_vec())?;
    for member in &members {
        assert_eq!(
            member.process(before.clone())?,
            application("creator", b"hello all 25 devices")
        );
    }

    // Remove 10 devices in ONE batched commit instead of 10 separate commits.
    let removed_ids: Vec<String> = (0..10).map(|i| format!("device-{i:02}")).collect();
    let removal_commit = creator.remove_members(removed_ids)?;
    assert_eq!(creator.members()?.len(), member_count + 1 - 10);

    for (i, member) in members.iter().enumerate() {
        let result = member.process(removal_commit.clone())?;
        if i < 10 {
            assert_eq!(result, ReceivedMessage::Removed);
        } else {
            assert!(matches!(result, ReceivedMessage::GroupUpdated { .. }));
        }
    }

    // Remaining 14 members decrypt post-removal traffic; removed devices cannot.
    let after = creator.encrypt(b"after bulk removal".to_vec())?;
    for (i, member) in members.iter().enumerate() {
        if i < 10 {
            assert!(member.process(after.clone()).is_err());
        } else {
            assert_eq!(
                member.process(after.clone())?,
                application("creator", b"after bulk removal")
            );
        }
    }

    // Verify the post-removal CNSA group snapshot stays bounded and restores cleanly.
    let storage_key = generate_storage_key();
    let snapshot = creator.export_state(storage_key.clone())?;
    assert!(
        snapshot.len() < 2 * 1024 * 1024,
        "25-device CNSA snapshot unexpectedly large: {} bytes",
        snapshot.len()
    );
    let restored = MlsClient::restore_state(snapshot, storage_key)?;
    assert_eq!(restored.members()?.len(), member_count + 1 - 10);
    Ok(())
}
