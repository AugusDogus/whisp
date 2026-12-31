use super::application_tests::serve;
use super::*;
use crate::MlsCiphersuite;
use std::net::TcpListener;

struct Peer {
    client: MlsClient,
    member: Member,
    cnsa_member: Member,
}

impl Peer {
    fn new(user_id: &str) -> Self {
        let device_id = uuid::Uuid::new_v4().to_string();
        let client = MlsClient::new(device_id.clone()).unwrap();
        let member = Member {
            device_id: device_id.clone(),
            user_id: user_id.into(),
            signature_key: encode_base64(client.signature_key().unwrap()),
        };
        let cnsa_member = Member {
            device_id,
            user_id: user_id.into(),
            signature_key: encode_base64(client.pq_signature_key().unwrap().unwrap()),
        };
        Self {
            client,
            member,
            cnsa_member,
        }
    }

    fn member_for(&self, ciphersuite: MlsCiphersuite) -> Member {
        if ciphersuite == MlsCiphersuite::Cnsa {
            self.cnsa_member.clone()
        } else {
            self.member.clone()
        }
    }

    fn package(&self, ciphersuite: MlsCiphersuite) -> Value {
        let member = self.member_for(ciphersuite);
        json!({
            "deviceId": member.device_id,
            "userId": member.user_id,
            "signatureKey": member.signature_key,
            "keyPackageId": uuid::Uuid::new_v4().to_string(),
            "data": encode_base64(self.client.key_package_for(ciphersuite).unwrap()),
        })
    }
}

struct Device {
    config: SendConfig,
    member: Member,
    cnsa_member: Member,
}

impl Device {
    fn new(listener: &TcpListener) -> Self {
        let root = std::env::temp_dir().join(uuid::Uuid::new_v4().to_string());
        fs::create_dir_all(root.join("conversations")).unwrap();
        let config = SendConfig {
            root: root.to_string_lossy().into_owned(),
            user_id: "alice".into(),
            device_id: uuid::Uuid::new_v4().to_string(),
            storage_key: crate::generate_storage_key(),
            cookie: "session=test".into(),
            base_url: format!("http://{}", listener.local_addr().unwrap()),
            uploadthing_version: String::new(),
            allow_insecure_http: true,
        };
        let identity = MlsClient::new(config.device_id.clone()).unwrap();
        write_private_file(
            format!("{}/identity.age", config.root),
            encode_base64(identity.export_state(config.storage_key.clone()).unwrap()),
        )
        .unwrap();
        let member = Member {
            device_id: config.device_id.clone(),
            user_id: "alice".into(),
            signature_key: encode_base64(identity.signature_key().unwrap()),
        };
        let cnsa_member = Member {
            device_id: config.device_id.clone(),
            user_id: "alice".into(),
            signature_key: encode_base64(identity.pq_signature_key().unwrap().unwrap()),
        };
        Self {
            config,
            member,
            cnsa_member,
        }
    }

    fn member_for(&self, ciphersuite: MlsCiphersuite) -> Member {
        if ciphersuite == MlsCiphersuite::Cnsa {
            self.cnsa_member.clone()
        } else {
            self.member.clone()
        }
    }

    fn descriptor(&self) -> Descriptor {
        Descriptor {
            version: 1,
            message_id: uuid::Uuid::new_v4().to_string(),
            sender_id: "alice".into(),
            group_id: None,
            key: crate::generate_storage_key(),
            mime_type: "image/jpeg".into(),
            thumbhash: None,
        }
    }

    /// Sends into a new conversation whose operation adds `peers`.
    fn send_new(
        &self,
        listener: TcpListener,
        peers: &[&Peer],
        ciphersuite: Option<MlsCiphersuite>,
        expect_append: bool,
    ) -> (Result<(), MlsError>, Vec<Value>) {
        let suite = ciphersuite.unwrap_or(MlsCiphersuite::Classical);
        let mut members = vec![self.member_for(suite)];
        members.extend(peers.iter().map(|p| p.member_for(suite)));
        let mut operation = json!({
            "operationId": uuid::Uuid::new_v4().to_string(),
            "members": members,
            "packages": peers.iter().map(|p| p.package(suite)).collect::<Vec<_>>(),
        });
        if let Some(suite) = ciphersuite {
            operation["ciphersuite"] = json!(suite.codepoint());
        }
        let address = listener.local_addr().unwrap();
        let routes = if expect_append {
            vec!["beginSend", "append"]
        } else {
            vec!["beginSend"]
        };
        let server = serve(listener, routes, move |index, input| {
            Some(if index == 0 {
                json!({"kind":"operation","operation":operation,"retainedMessageIds":[]})
            } else {
                json!({"revision": input["commits"].as_array().unwrap().len() + 1})
            })
        });
        let config = SendConfig {
            base_url: format!("http://{address}"),
            ..self.config.clone()
        };
        let api = Api::new(&config).unwrap();
        let id = uuid::Uuid::new_v4().to_string();
        let result = send(&api, &id, &self.descriptor(), true, false, &[]);
        (result, server.join().unwrap())
    }
}

impl Drop for Device {
    fn drop(&mut self) {
        fs::remove_dir_all(&self.config.root).unwrap();
    }
}

fn join(peer: &Peer, append: &Value) -> MlsCiphersuite {
    let commits = append["commits"].as_array().unwrap();
    let welcome = commits[0]["welcome"].as_str().unwrap();
    peer.client
        .join_group(decode_base64(welcome.into()).unwrap())
        .unwrap();
    for commit in &commits[1..] {
        peer.client
            .process(decode_base64(commit["data"].as_str().unwrap().into()).unwrap())
            .unwrap();
    }
    let ReceivedMessage::Application { .. } = peer
        .client
        .process(decode_base64(append["ciphertext"].as_str().unwrap().into()).unwrap())
        .unwrap()
    else {
        panic!("Expected the descriptor application");
    };
    peer.client.ciphersuite().unwrap()
}

fn bind() -> TcpListener {
    TcpListener::bind("127.0.0.1:0").unwrap()
}

#[test]
fn native_send_creates_the_group_with_the_operation_ciphersuite() {
    let listener = bind();
    let device = Device::new(&listener);
    let bob = Peer::new("bob");
    let (result, requests) =
        device.send_new(listener, &[&bob], Some(MlsCiphersuite::PostQuantum), true);
    result.unwrap();
    assert_eq!(join(&bob, &requests[1]), MlsCiphersuite::PostQuantum);

    // Servers that predate suites omit it; those groups stay classical.
    let listener = bind();
    let legacy = Device::new(&listener);
    let carol = Peer::new("carol");
    let (result, requests) = legacy.send_new(listener, &[&carol], None, true);
    result.unwrap();
    assert_eq!(join(&carol, &requests[1]), MlsCiphersuite::Classical);
}

#[test]
fn classical_replacement_of_a_post_quantum_scope_requires_a_new_device() {
    let listener = bind();
    let device = Device::new(&listener);
    let bob = Peer::new("bob");
    let (result, _) = device.send_new(listener, &[&bob], Some(MlsCiphersuite::PostQuantum), true);
    result.unwrap();

    // Same users and devices: the server asked for a silent downgrade.
    let (result, requests) =
        device.send_new(bind(), &[&bob], Some(MlsCiphersuite::Classical), false);
    assert!(matches!(
        result,
        Err(MlsError::Protocol { ref operation, .. })
            if operation == "post-quantum downgrade verification"
    ));
    assert_eq!(requests.len(), 1, "nothing is appended after a refusal");

    // A newly added classical-only device legitimately requires classical.
    let bob_expo = Peer::new("bob");
    let (result, _) = device.send_new(
        bind(),
        &[&bob, &bob_expo],
        Some(MlsCiphersuite::Classical),
        true,
    );
    result.unwrap();
    // Old servers omit the suite; a pinned scope is still protected.
    let (result, _) = device.send_new(bind(), &[&bob], None, false);
    assert!(matches!(result, Err(MlsError::Protocol { .. })));
}

#[test]
fn removing_a_user_from_a_post_quantum_group_does_not_unpin_the_remaining_devices() {
    let listener = bind();
    let device = Device::new(&listener);
    let bob = Peer::new("bob");
    let carol = Peer::new("carol");
    let (result, _) = device.send_new(
        listener,
        &[&bob, &carol],
        Some(MlsCiphersuite::PostQuantum),
        true,
    );
    result.unwrap();

    // Carol left; every remaining device was in the PQ group, so a classical
    // group for them is a downgrade even though the user set changed.
    let (result, requests) =
        device.send_new(bind(), &[&bob], Some(MlsCiphersuite::Classical), false);
    assert!(matches!(
        result,
        Err(MlsError::Protocol { ref operation, .. })
            if operation == "post-quantum downgrade verification"
    ));
    assert_eq!(requests.len(), 1, "nothing is appended after a refusal");
}

#[test]
fn unknown_operation_ciphersuites_are_rejected_before_encrypting() {
    let listener = bind();
    let device = Device::new(&listener);
    let bob = Peer::new("bob");
    let operation = json!({
        "operationId": uuid::Uuid::new_v4().to_string(),
        "members": [device.member, bob.member],
        "packages": [bob.package(MlsCiphersuite::Classical)],
        "ciphersuite": 2,
    });
    let server = serve(listener, vec!["beginSend"], move |_, _| {
        Some(json!({"kind":"operation","operation":operation,"retainedMessageIds":[]}))
    });
    let api = Api::new(&device.config).unwrap();
    let result = send(
        &api,
        &uuid::Uuid::new_v4().to_string(),
        &device.descriptor(),
        true,
        false,
        &[],
    );
    assert!(matches!(result, Err(MlsError::Protocol { .. })));
    server.join().unwrap();
}

#[test]
fn pins_stored_per_user_set_still_protect_their_devices() {
    let device = Device::new(&bind());
    let bob = Peer::new("bob");
    let legacy = json!({ "[\"alice\",\"bob\"]": [device.member.device_id, bob.member.device_id] });
    write_private_file(
        format!("{}/suite-pins.age", device.config.root),
        encode_base64(
            crate::seal_local(legacy.to_string(), device.config.storage_key.clone()).unwrap(),
        ),
    )
    .unwrap();
    let members = [device.member.clone(), bob.member.clone()];
    assert!(suite::verify_suite(&device.config, MlsCiphersuite::Classical, &members).is_err());
    suite::record(&device.config, MlsCiphersuite::PostQuantum, &members[..1]).unwrap();
    assert!(suite::verify_suite(&device.config, MlsCiphersuite::Classical, &members).is_err());
    // Legacy pins record PostQuantum, so upgrading to Cnsa is allowed.
    suite::verify_suite(&device.config, MlsCiphersuite::Cnsa, &members).unwrap();
    let carol = Peer::new("carol");
    suite::verify_suite(
        &device.config,
        MlsCiphersuite::Classical,
        &[device.member.clone(), carol.member.clone()],
    )
    .unwrap();
}

#[test]
fn concurrent_conversations_never_lose_each_others_pins() {
    let device = Device::new(&bind());
    let members: Vec<Member> = (0..16).map(|_| Peer::new("bob").member).collect();
    // Publications of one send record pins at once (`publish_all`).
    std::thread::scope(|scope| {
        for member in &members {
            let (config, own) = (&device.config, device.member.clone());
            scope.spawn(move || {
                suite::record(config, MlsCiphersuite::PostQuantum, &[own, member.clone()]).unwrap()
            });
        }
    });
    for member in &members {
        // Every recorded device stays pinned: classical is refused for it.
        assert!(
            suite::verify_suite(
                &device.config,
                MlsCiphersuite::Classical,
                &[device.member.clone(), member.clone()]
            )
            .is_err(),
            "a concurrent record dropped {}",
            member.device_id
        );
    }
    let unpinned = Peer::new("carol").member;
    suite::verify_suite(
        &device.config,
        MlsCiphersuite::Classical,
        &[device.member.clone(), unpinned],
    )
    .unwrap();
}

#[test]
fn cnsa_upgrade_coexists_with_ed25519_pins_and_blocks_silent_downgrade_to_xwing() {
    let listener = bind();
    let device = Device::new(&listener);
    let bob = Peer::new("bob");

    // Start on X-Wing (0x004F, Ed25519 peer pin), then upgrade to CNSA 2.0 (0x0906, ML-DSA-87 pin).
    let (result, _) = device.send_new(listener, &[&bob], Some(MlsCiphersuite::PostQuantum), true);
    result.unwrap();
    let (result, requests) = device.send_new(bind(), &[&bob], Some(MlsCiphersuite::Cnsa), true);
    result.unwrap();
    assert_eq!(join(&bob, &requests[1]), MlsCiphersuite::Cnsa);

    // Same devices cannot silently drop from CNSA 2.0 back to X-Wing or classical.
    for lower in [MlsCiphersuite::PostQuantum, MlsCiphersuite::Classical] {
        let (result, requests) = device.send_new(bind(), &[&bob], Some(lower), false);
        assert!(matches!(
            result,
            Err(MlsError::Protocol { ref operation, .. })
                if operation == "post-quantum downgrade verification"
        ));
        assert_eq!(requests.len(), 1);
    }

    // Adding an older X-Wing-only device legitimately allows 0x004F, and the
    // original Ed25519 peer pin for Bob is still intact.
    let bob_older = Peer::new("bob");
    let (result, _) = device.send_new(
        bind(),
        &[&bob, &bob_older],
        Some(MlsCiphersuite::PostQuantum),
        true,
    );
    result.unwrap();
}
