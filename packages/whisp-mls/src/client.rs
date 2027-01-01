use std::sync::{Mutex, MutexGuard};

use openmls::prelude::*;
use openmls_basic_credential::SignatureKeyPair;
use openmls_rust_crypto::OpenMlsRustCrypto;
use openmls_traits::{OpenMlsProvider, storage::StorageProvider};
use tls_codec::{Deserialize, Serialize};

use crate::MlsError;

/// Classical and X-Wing sign with Ed25519; CNSA 2.0 signs with ML-DSA-87.
/// See docs/native/pq-mls.md.
#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum MlsCiphersuite {
    /// `MLS_128_DHKEMX25519_AES128GCM_SHA256_Ed25519`, the original suite.
    Classical,
    /// `MLS_128_MLKEM768X25519_AES128GCM_SHA256_Ed25519` (X-Wing, draft codepoint).
    PostQuantum,
    /// `MLS_256_MLKEM1024_AES256GCM_SHA512_MLDSA87` (NSA CNSA 2.0, draft codepoint).
    Cnsa,
}

impl MlsCiphersuite {
    const fn suite(self) -> Ciphersuite {
        match self {
            Self::Classical => Ciphersuite::MLS_128_DHKEMX25519_AES128GCM_SHA256_Ed25519,
            Self::PostQuantum => Ciphersuite::MLS_128_MLKEM768X25519_AES128GCM_SHA256_Ed25519,
            Self::Cnsa => Ciphersuite::MLS_256_MLKEM1024_AES256GCM_SHA512_MLDSA87,
        }
    }

    /// The MLS codepoint the server stores for KeyPackages and conversations.
    pub fn codepoint(self) -> u16 {
        u16::from(self.suite())
    }

    pub fn from_codepoint(codepoint: u16) -> Option<Self> {
        [Self::Classical, Self::PostQuantum, Self::Cnsa]
            .into_iter()
            .find(|suite| suite.codepoint() == codepoint)
    }

    pub fn is_post_quantum(self) -> bool {
        matches!(self, Self::PostQuantum | Self::Cnsa)
    }

    pub(crate) const fn rank(self) -> u8 {
        match self {
            Self::Classical => 0,
            Self::PostQuantum => 1,
            Self::Cnsa => 2,
        }
    }

    fn from_suite(suite: Ciphersuite) -> Result<Self, MlsError> {
        Self::from_codepoint(u16::from(suite))
            .ok_or_else(|| MlsError::protocol("group ciphersuite recognition"))
    }

    /// Classical leaves advertise exactly the pre-PQ default list, so enabling
    /// PQ suites leaves classical KeyPackages and leaf nodes unchanged.
    fn capabilities(self, extensions: Vec<ExtensionType>) -> Capabilities {
        let mut suites = vec![
            Ciphersuite::MLS_128_DHKEMX25519_AES128GCM_SHA256_Ed25519,
            Ciphersuite::MLS_128_DHKEMP256_AES128GCM_SHA256_P256,
            Ciphersuite::MLS_128_DHKEMX25519_CHACHA20POLY1305_SHA256_Ed25519,
        ];
        match self {
            Self::Classical => (),
            Self::PostQuantum => suites.push(self.suite()),
            Self::Cnsa => {
                suites.push(Self::PostQuantum.suite());
                suites.push(Self::Cnsa.suite());
            }
        }
        Capabilities::builder()
            .ciphersuites(suites)
            .extensions(extensions)
            .build()
    }
}

const SIGNATURE_SCHEME: SignatureScheme = SignatureScheme::ED25519;
const PQ_SIGNATURE_SCHEME: SignatureScheme = SignatureScheme::MLDSA87;
const MAX_WIRE_BYTES: usize = 4 * 1024 * 1024;
/// Snapshots stay on the device. A full 200-device CNSA 2.0 group needs
/// room for ML-KEM-1024 and ML-DSA-87 tree material, and a refused snapshot
/// can never be opened again.
const MAX_SNAPSHOT_BYTES: usize = 32 * 1024 * 1024;
const MAX_PLAINTEXT_BYTES: usize = 64 * 1024;

// whisp has no out-of-band ratchet tree. Every inviter must include it in
// the Welcome, including members who joined a group created by another device.
fn join_config() -> MlsGroupJoinConfig {
    MlsGroupJoinConfig::builder()
        .use_ratchet_tree_extension(true)
        .wire_format_policy(PURE_CIPHERTEXT_WIRE_FORMAT_POLICY)
        .build()
}

#[derive(uniffi::Record)]
pub struct Invitation {
    /// Deliver to existing members before subsequent application messages.
    pub commit: Vec<u8>,
    /// Deliver only to the newly added device.
    pub welcome: Vec<u8>,
}

#[derive(Debug, PartialEq, uniffi::Enum)]
pub enum ReceivedMessage {
    Application { sender: String, plaintext: Vec<u8> },
    GroupUpdated { epoch: u64 },
    Removed,
}

struct State {
    provider: OpenMlsRustCrypto,
    signer: SignatureKeyPair,
    credential: CredentialWithKey,
    pq_signer: Option<SignatureKeyPair>,
    pq_credential: Option<CredentialWithKey>,
    group: Option<MlsGroup>,
}

impl State {
    fn signer_for(
        &self,
        suite: MlsCiphersuite,
    ) -> Result<(&SignatureKeyPair, &CredentialWithKey), MlsError> {
        match suite {
            MlsCiphersuite::Classical | MlsCiphersuite::PostQuantum => {
                Ok((&self.signer, &self.credential))
            }
            MlsCiphersuite::Cnsa => match (&self.pq_signer, &self.pq_credential) {
                (Some(signer), Some(credential)) => Ok((signer, credential)),
                _ => Err(MlsError::protocol("post-quantum signature identity")),
            },
        }
    }
}

/// A persistent MLS group, restored from authenticated encrypted storage.
/// Callers durably checkpoint mutations before publishing to the delivery log.
#[derive(uniffi::Object)]
pub struct MlsClient {
    state: Mutex<State>,
}

#[uniffi::export]
impl MlsClient {
    #[uniffi::constructor]
    pub fn new(device_id: String) -> Result<Self, MlsError> {
        if device_id.trim().is_empty() || device_id.len() > 128 {
            return Err(MlsError::input("device ID", "Use 1 to 128 UTF-8 bytes."));
        }
        let signer = SignatureKeyPair::new(SIGNATURE_SCHEME)
            .map_err(|_| MlsError::protocol("signature key generation"))?;
        let basic: Credential = BasicCredential::new(device_id.into_bytes()).into();
        let credential = CredentialWithKey {
            credential: basic.clone(),
            signature_key: signer.to_public_vec().into(),
        };
        let pq_signer = SignatureKeyPair::new(PQ_SIGNATURE_SCHEME)
            .map_err(|_| MlsError::protocol("post-quantum signature key generation"))?;
        let pq_credential = CredentialWithKey {
            credential: basic,
            signature_key: pq_signer.to_public_vec().into(),
        };
        Ok(Self {
            state: Mutex::new(State {
                provider: OpenMlsRustCrypto::default(),
                signer,
                credential,
                pq_signer: Some(pq_signer),
                pq_credential: Some(pq_credential),
                group: None,
            }),
        })
    }

    pub fn signature_key(&self) -> Result<Vec<u8>, MlsError> {
        Ok(self.lock()?.signer.to_public_vec())
    }

    /// ML-DSA-87 public signing key for CNSA 2.0 (`0x0906`) conversations.
    /// `None` only on legacy snapshots restored before `ensure_pq_signer`.
    pub fn pq_signature_key(&self) -> Result<Option<Vec<u8>>, MlsError> {
        Ok(self
            .lock()?
            .pq_signer
            .as_ref()
            .map(SignatureKeyPair::to_public_vec))
    }

    /// Generates an ML-DSA-87 signing keypair for an upgraded legacy identity
    /// that only has Ed25519. Returns `true` if a new keypair was generated and
    /// the caller must durably export `identity.age` before registering it.
    pub fn ensure_pq_signer(&self) -> Result<bool, MlsError> {
        let mut state = self.lock()?;
        if state.pq_signer.is_some() && state.pq_credential.is_some() {
            return Ok(false);
        }
        let pq_signer = SignatureKeyPair::new(PQ_SIGNATURE_SCHEME)
            .map_err(|_| MlsError::protocol("post-quantum signature key generation"))?;
        let pq_credential = CredentialWithKey {
            credential: state.credential.credential.clone(),
            signature_key: pq_signer.to_public_vec().into(),
        };
        state.pq_signer = Some(pq_signer);
        state.pq_credential = Some(pq_credential);
        Ok(true)
    }

    /// The provider includes secret trees, ratchets, and pending KeyPackages.
    pub fn export_state(&self, storage_key: String) -> Result<Vec<u8>, MlsError> {
        let state = self.lock()?;
        let storage = state
            .provider
            .storage()
            .values
            .read()
            .map_err(|_| MlsError::SessionUnavailable)?;
        let snapshot = IdentitySnapshot {
            version: IDENTITY_SNAPSHOT_VERSION,
            group_id: state
                .group
                .as_ref()
                .map(|g| g.group_id().as_slice().to_vec()),
            signer: &state.signer,
            credential: &state.credential,
            pq_signer: state.pq_signer.as_ref(),
            pq_credential: state.pq_credential.as_ref(),
            storage: storage
                .iter()
                .map(|(k, v)| (k.clone(), v.clone()))
                .collect(),
        };
        let bytes = zeroize::Zeroizing::new(
            serde_json::to_vec(&snapshot).map_err(|_| MlsError::protocol("identity encoding"))?,
        );
        crate::attachment::seal(&bytes, &storage_key)
    }

    #[uniffi::constructor]
    pub fn restore_state(snapshot: Vec<u8>, storage_key: String) -> Result<Self, MlsError> {
        OpenedState::open(&snapshot, &storage_key)?.restore()
    }

    pub fn members(&self) -> Result<Vec<DeviceCredential>, MlsError> {
        let state = self.lock()?;
        let group = state.group.as_ref().ok_or(MlsError::NotJoined)?;
        group
            .members()
            .map(|m| {
                let credential = BasicCredential::try_from(m.credential)
                    .map_err(|_| MlsError::protocol("member credential"))?;
                Ok(DeviceCredential {
                    device_id: String::from_utf8(credential.identity().to_vec())
                        .map_err(|_| MlsError::protocol("member identity"))?,
                    signature_key: m.signature_key,
                })
            })
            .collect()
    }

    pub fn ciphersuite(&self) -> Result<MlsCiphersuite, MlsError> {
        MlsCiphersuite::from_suite(
            self.lock()?
                .group
                .as_ref()
                .ok_or(MlsError::NotJoined)?
                .ciphersuite(),
        )
    }

    pub fn group_id(&self) -> Result<Vec<u8>, MlsError> {
        Ok(self
            .lock()?
            .group
            .as_ref()
            .ok_or(MlsError::NotJoined)?
            .group_id()
            .as_slice()
            .to_vec())
    }

    /// Refresh post-compromise security on membership changes and the sender's
    /// bounded refresh schedule. Ordinary applications use the MLS secret tree.
    pub fn update_keys(&self) -> Result<Vec<u8>, MlsError> {
        let mut state = self.lock()?;
        let suite = MlsCiphersuite::from_suite(
            state
                .group
                .as_ref()
                .ok_or(MlsError::NotJoined)?
                .ciphersuite(),
        )?;
        let State {
            provider,
            signer,
            pq_signer,
            group,
            ..
        } = &mut *state;
        let active_signer = match suite {
            MlsCiphersuite::Classical | MlsCiphersuite::PostQuantum => &*signer,
            MlsCiphersuite::Cnsa => pq_signer
                .as_ref()
                .ok_or_else(|| MlsError::protocol("post-quantum signature identity"))?,
        };
        let group = group.as_mut().ok_or(MlsError::NotJoined)?;
        let bundle = group
            .self_update(provider, active_signer, LeafNodeParameters::default())
            .map_err(|_| MlsError::protocol("self update"))?;
        let commit = encode(bundle.commit())?;
        group
            .merge_pending_commit(provider)
            .map_err(|_| MlsError::protocol("self update merge"))?;
        Ok(commit)
    }

    /// A classical KeyPackage, unchanged for existing callers.
    pub fn key_package(&self) -> Result<Vec<u8>, MlsError> {
        self.key_package_for(MlsCiphersuite::Classical)
    }

    /// PQ-capable devices publish KeyPackages for both suites.
    pub fn key_package_for(&self, ciphersuite: MlsCiphersuite) -> Result<Vec<u8>, MlsError> {
        self.build_key_package(ciphersuite, false)
    }

    /// A classical last-resort KeyPackage, unchanged for existing callers.
    pub fn last_resort_key_package(&self) -> Result<Vec<u8>, MlsError> {
        self.last_resort_key_package_for(MlsCiphersuite::Classical)
    }

    /// Reusable once one-time keys of this suite run out. Joining keeps its
    /// private key, so one saved state can accept several Welcomes. A device
    /// keeps one last-resort key per suite it supports.
    pub fn last_resort_key_package_for(
        &self,
        ciphersuite: MlsCiphersuite,
    ) -> Result<Vec<u8>, MlsError> {
        self.build_key_package(ciphersuite, true)
    }

    /// Creates a classical group, unchanged for existing callers.
    pub fn create_group(&self, group_id: Vec<u8>) -> Result<(), MlsError> {
        self.create_group_with(group_id, MlsCiphersuite::Classical)
    }

    /// A group's suite is fixed; changing it requires a replacement group.
    pub fn create_group_with(
        &self,
        group_id: Vec<u8>,
        ciphersuite: MlsCiphersuite,
    ) -> Result<(), MlsError> {
        if group_id.is_empty() || group_id.len() > 128 {
            return Err(MlsError::input("group ID", "Use 1 to 128 bytes."));
        }
        let mut state = self.lock()?;
        if state.group.is_some() {
            return Err(MlsError::AlreadyJoined);
        }
        let config = MlsGroupCreateConfig::builder()
            .ciphersuite(ciphersuite.suite())
            .capabilities(ciphersuite.capabilities(Vec::new()))
            .use_ratchet_tree_extension(true)
            .wire_format_policy(PURE_CIPHERTEXT_WIRE_FORMAT_POLICY)
            .build();
        let (signer, credential) = state.signer_for(ciphersuite)?;
        let group = MlsGroup::new_with_group_id(
            &state.provider,
            signer,
            &config,
            GroupId::from_slice(&group_id),
            credential.clone(),
        )
        .map_err(|_| MlsError::protocol("group creation"))?;
        state.group = Some(group);
        Ok(())
    }

    pub fn add_member(&self, key_package: Vec<u8>) -> Result<Invitation, MlsError> {
        self.add_members(vec![key_package])
    }

    pub fn add_members(&self, key_packages: Vec<Vec<u8>>) -> Result<Invitation, MlsError> {
        if key_packages.is_empty() || key_packages.len() > 200 {
            return Err(MlsError::input(
                "members",
                "Add 1 to 200 devices at a time.",
            ));
        }
        let mut state = self.lock()?;
        let suite = state
            .group
            .as_ref()
            .ok_or(MlsError::NotJoined)?
            .ciphersuite();
        let mut packages = Vec::with_capacity(key_packages.len());
        for bytes in key_packages {
            let MlsMessageBodyIn::KeyPackage(package) = decode(&bytes)?.extract() else {
                return Err(MlsError::input(
                    "key package",
                    "Expected an MLS KeyPackage message.",
                ));
            };
            let package = package
                .validate(state.provider.crypto(), ProtocolVersion::Mls10)
                .map_err(|_| MlsError::protocol("key package validation"))?;
            if package.ciphersuite() != suite {
                return Err(MlsError::input(
                    "key package",
                    "Its ciphersuite differs from the conversation's. Claim a KeyPackage for the conversation's ciphersuite.",
                ));
            }
            packages.push(package);
        }
        let group_suite = MlsCiphersuite::from_suite(suite)?;
        let State {
            provider,
            signer,
            pq_signer,
            group,
            ..
        } = &mut *state;
        let active_signer = match group_suite {
            MlsCiphersuite::Classical | MlsCiphersuite::PostQuantum => &*signer,
            MlsCiphersuite::Cnsa => pq_signer
                .as_ref()
                .ok_or_else(|| MlsError::protocol("post-quantum signature identity"))?,
        };
        let group = group.as_mut().ok_or(MlsError::NotJoined)?;
        // Earlier joiners persisted OpenMLS's default (no tree). Repair that
        // setting before their next invitation without changing group history.
        let config = join_config();
        if group.configuration() != &config {
            group
                .set_configuration(provider.storage(), &config)
                .map_err(|_| MlsError::protocol("invitation configuration"))?;
        }
        let (commit, welcome, _) = group
            .add_members(provider, active_signer, &packages)
            .map_err(|_| MlsError::protocol("member addition"))?;
        let invitation = Invitation {
            commit: encode(&commit)?,
            welcome: encode(&welcome)?,
        };
        group
            .merge_pending_commit(provider)
            .map_err(|_| MlsError::protocol("add commit merge"))?;
        Ok(invitation)
    }

    pub fn join_group(&self, welcome: Vec<u8>) -> Result<(), MlsError> {
        let MlsMessageBodyIn::Welcome(welcome) = decode(&welcome)?.extract() else {
            return Err(MlsError::input(
                "welcome",
                "Expected an MLS Welcome message.",
            ));
        };
        let mut state = self.lock()?;
        if state.group.is_some() {
            return Err(MlsError::AlreadyJoined);
        }
        let invited: Vec<_> = welcome.secrets().iter().map(|s| s.new_member()).collect();
        state.group = Some(
            StagedWelcome::new_from_welcome(&state.provider, &join_config(), welcome, None)
                .map_err(|error| match error {
                    // Report the failed step, never the Welcome or the provider's error text.
                    WelcomeError::MissingRatchetTree => MlsError::protocol("missing Welcome tree"),
                    WelcomeError::NoMatchingKeyPackage => MlsError::protocol("Welcome key package"),
                    WelcomeError::PrivateInitKeyNotFound
                    | WelcomeError::NoMatchingEncryptionKey
                    | WelcomeError::JoinerSecretNotFound => {
                        MlsError::protocol("Welcome key lookup")
                    }
                    WelcomeError::UnableToDecrypt | WelcomeError::GroupSecrets(_) => {
                        MlsError::protocol("Welcome decryption")
                    }
                    WelcomeError::ConfirmationTagMismatch
                    | WelcomeError::InvalidGroupInfoSignature => {
                        MlsError::protocol("Welcome authentication")
                    }
                    WelcomeError::CiphersuiteMismatch
                    | WelcomeError::UnsupportedCiphersuite(_)
                    | WelcomeError::UnsupportedMlsVersion
                    | WelcomeError::UnsupportedCapability
                    | WelcomeError::UnsupportedExtensions => {
                        MlsError::protocol("Welcome compatibility")
                    }
                    WelcomeError::StorageError(_) => MlsError::protocol("Welcome storage"),
                    WelcomeError::GroupAlreadyExists => {
                        MlsError::protocol("Welcome existing group")
                    }
                    _ => MlsError::protocol("Welcome validation"),
                })?
                .into_group(&state.provider)
                .map_err(|_| MlsError::protocol("group join"))?,
        );
        // OpenMLS keeps last-resort KeyPackages after a join. The device keeps
        // its reusable key in a separate file, so the conversation snapshot
        // must not carry that private init key for the conversation's life.
        for reference in &invited {
            state
                .provider
                .storage()
                .delete_key_package(reference)
                .map_err(|_| MlsError::protocol("joined key package removal"))?;
        }
        Ok(())
    }

    pub fn encrypt(&self, plaintext: Vec<u8>) -> Result<Vec<u8>, MlsError> {
        if plaintext.len() > MAX_PLAINTEXT_BYTES {
            return Err(MlsError::input(
                "message",
                "Maximum size is 64 KiB. Encrypt attachments separately.",
            ));
        }
        let mut state = self.lock()?;
        let suite = MlsCiphersuite::from_suite(
            state
                .group
                .as_ref()
                .ok_or(MlsError::NotJoined)?
                .ciphersuite(),
        )?;
        let State {
            provider,
            signer,
            pq_signer,
            group,
            ..
        } = &mut *state;
        let active_signer = match suite {
            MlsCiphersuite::Classical | MlsCiphersuite::PostQuantum => &*signer,
            MlsCiphersuite::Cnsa => pq_signer
                .as_ref()
                .ok_or_else(|| MlsError::protocol("post-quantum signature identity"))?,
        };
        let group = group.as_mut().ok_or(MlsError::NotJoined)?;
        let message = group
            .create_message(provider, active_signer, &plaintext)
            .map_err(|_| MlsError::protocol("message encryption"))?;
        encode(&message)
    }

    pub fn process(&self, message: Vec<u8>) -> Result<ReceivedMessage, MlsError> {
        let message = decode(&message)?.try_into_protocol_message().map_err(|_| {
            MlsError::input("message", "Expected an MLS application message or commit.")
        })?;
        let mut state = self.lock()?;
        let State {
            provider, group, ..
        } = &mut *state;
        let group = group.as_mut().ok_or(MlsError::NotJoined)?;
        let processed = group
            .process_message(provider, message)
            .map_err(|_| MlsError::protocol("message authentication/decryption"))?;
        let credential = processed.credential().clone();
        match processed.into_content() {
            ProcessedMessageContent::ApplicationMessage(application) => {
                let basic = BasicCredential::try_from(credential)
                    .map_err(|_| MlsError::protocol("sender credential decoding"))?;
                let sender = String::from_utf8(basic.identity().to_vec())
                    .map_err(|_| MlsError::protocol("sender identity decoding"))?;
                Ok(ReceivedMessage::Application {
                    sender,
                    plaintext: application.into_bytes(),
                })
            }
            ProcessedMessageContent::StagedCommitMessage(commit) => {
                group
                    .merge_staged_commit(provider, *commit)
                    .map_err(|_| MlsError::protocol("received commit merge"))?;
                if group.is_active() {
                    Ok(ReceivedMessage::GroupUpdated {
                        epoch: group.epoch().as_u64(),
                    })
                } else {
                    Ok(ReceivedMessage::Removed)
                }
            }
            _ => Err(MlsError::input(
                "message",
                "Send proposals as ordered commits.",
            )),
        }
    }

    pub fn remove_member(&self, device_id: String) -> Result<Vec<u8>, MlsError> {
        self.remove_members(vec![device_id])
    }

    pub fn remove_members(&self, device_ids: Vec<String>) -> Result<Vec<u8>, MlsError> {
        if device_ids.is_empty() {
            return Err(MlsError::input(
                "device_ids",
                "must contain at least one device ID to remove",
            ));
        }
        let mut state = self.lock()?;
        let suite = MlsCiphersuite::from_suite(
            state
                .group
                .as_ref()
                .ok_or(MlsError::NotJoined)?
                .ciphersuite(),
        )?;
        let State {
            provider,
            signer,
            pq_signer,
            group,
            ..
        } = &mut *state;
        let active_signer = match suite {
            MlsCiphersuite::Classical | MlsCiphersuite::PostQuantum => &*signer,
            MlsCiphersuite::Cnsa => pq_signer
                .as_ref()
                .ok_or_else(|| MlsError::protocol("post-quantum signature identity"))?,
        };
        let group = group.as_mut().ok_or(MlsError::NotJoined)?;
        let mut matched = std::collections::HashSet::new();
        let mut indices = Vec::new();
        for member in group.members() {
            let Ok(credential) = BasicCredential::try_from(member.credential) else {
                continue;
            };
            if let Some(id) = device_ids
                .iter()
                .find(|id| credential.identity() == id.as_bytes())
            {
                matched.insert(id.as_str());
                indices.push(member.index);
            }
        }
        if indices.is_empty() || device_ids.iter().any(|id| !matched.contains(id.as_str())) {
            return Err(MlsError::MemberNotFound);
        }
        let (commit, _, _) = group
            .remove_members(provider, active_signer, &indices)
            .map_err(|_| MlsError::protocol("member removal"))?;
        let encoded = encode(&commit)?;
        group
            .merge_pending_commit(provider)
            .map_err(|_| MlsError::protocol("remove commit merge"))?;
        Ok(encoded)
    }
}

impl MlsClient {
    fn build_key_package(
        &self,
        ciphersuite: MlsCiphersuite,
        last_resort: bool,
    ) -> Result<Vec<u8>, MlsError> {
        let state = self.lock()?;
        let builder = KeyPackage::builder();
        let builder = if last_resort {
            // KeyPackage extensions must be declared in the leaf capabilities.
            builder
                .mark_as_last_resort()
                .leaf_node_capabilities(ciphersuite.capabilities(vec![ExtensionType::LastResort]))
        } else {
            builder.leaf_node_capabilities(ciphersuite.capabilities(Vec::new()))
        };
        let (signer, credential) = state.signer_for(ciphersuite)?;
        let bundle = builder
            .build(
                ciphersuite.suite(),
                &state.provider,
                signer,
                credential.clone(),
            )
            .map_err(|_| MlsError::protocol("key package generation"))?;
        encode(&MlsMessageOut::from(bundle.key_package().clone()))
    }
    /// Reject an invalid application without consuming receive keys or applying
    /// a commit disguised as an application. Local failures remain fatal.
    pub(crate) fn process_application(
        &self,
        bytes: Vec<u8>,
        expected_sender: &str,
    ) -> Result<Option<Vec<u8>>, MlsError> {
        let message = match decode(&bytes) {
            Ok(message) => match message.try_into_protocol_message() {
                Ok(message) if message.content_type() == ContentType::Application => message,
                _ => return Ok(None),
            },
            Err(_) => return Ok(None),
        };
        let mut state = self.lock()?;
        let State {
            provider, group, ..
        } = &mut *state;
        let active = group.as_mut().ok_or(MlsError::NotJoined)?;
        let group_id = active.group_id().clone();
        // OpenMLS may advance the secret tree before authentication fails.
        // Copy its in-memory store, avoiding encrypted snapshot work per message.
        let checkpoint = provider
            .storage()
            .values
            .read()
            .map_err(|_| MlsError::SessionUnavailable)?
            .clone();
        let result = match active.process_message(provider, message) {
            Ok(processed) => {
                let sender = BasicCredential::try_from(processed.credential().clone());
                match (sender, processed.into_content()) {
                    (Ok(sender), ProcessedMessageContent::ApplicationMessage(application))
                        if sender.identity() == expected_sender.as_bytes() =>
                    {
                        Ok(Some(application.into_bytes()))
                    }
                    _ => Ok(None),
                }
            }
            Err(
                ProcessMessageError::StorageError(_)
                | ProcessMessageError::LibraryError(_)
                | ProcessMessageError::GroupStateError(_),
            ) => Err(MlsError::protocol("application receive state")),
            Err(_) => Ok(None),
        };
        if !matches!(&result, Ok(Some(_))) {
            *provider
                .storage()
                .values
                .write()
                .map_err(|_| MlsError::SessionUnavailable)? = checkpoint;
            *group = Some(
                MlsGroup::load(provider.storage(), &group_id)
                    .map_err(|_| MlsError::protocol("application receive rollback"))?
                    .ok_or(MlsError::NotJoined)?,
            );
        }
        result
    }

    pub(crate) fn sign_receipt(&self, message: &[u8]) -> Result<Vec<u8>, MlsError> {
        use openmls_traits::signatures::Signer;
        self.lock()?
            .signer
            .sign(message)
            .map_err(|_| MlsError::protocol("receipt signature"))
    }

    pub(crate) fn epoch(&self) -> Result<u64, MlsError> {
        Ok(self
            .lock()?
            .group
            .as_ref()
            .ok_or(MlsError::NotJoined)?
            .epoch()
            .as_u64())
    }

    fn lock(&self) -> Result<MutexGuard<'_, State>, MlsError> {
        self.state.lock().map_err(|_| MlsError::SessionUnavailable)
    }
}

fn encode(message: &MlsMessageOut) -> Result<Vec<u8>, MlsError> {
    message
        .tls_serialize_detached()
        .map_err(|_| MlsError::protocol("wire encoding"))
}

fn decode(bytes: &[u8]) -> Result<MlsMessageIn, MlsError> {
    if bytes.is_empty() || bytes.len() > MAX_WIRE_BYTES {
        return Err(MlsError::input("MLS payload", "Expected 1 byte to 4 MiB."));
    }
    MlsMessageIn::tls_deserialize_exact(bytes).map_err(|_| {
        MlsError::input(
            "MLS payload",
            "The complete payload must be a valid MLS 1.0 message.",
        )
    })
}

/// A decrypted state snapshot, kept only for the operation that opened it
/// (zeroized on drop). Restoring several clients from one snapshot, as
/// KeyPackage generation does, decrypts the sealed file once instead of once
/// per client.
pub struct OpenedState {
    bytes: zeroize::Zeroizing<Vec<u8>>,
}

impl OpenedState {
    pub fn open(snapshot: &[u8], storage_key: &str) -> Result<Self, MlsError> {
        if snapshot.len() > MAX_SNAPSHOT_BYTES {
            return Err(MlsError::input("snapshot", "Maximum size is 32 MiB."));
        }
        Ok(Self {
            bytes: zeroize::Zeroizing::new(crate::attachment::open(snapshot, storage_key)?),
        })
    }

    /// A fresh client with the snapshot's state, independent of every other
    /// client restored from it.
    pub fn restore(&self) -> Result<MlsClient, MlsError> {
        let saved: SavedIdentity = serde_json::from_slice(&self.bytes)
            .map_err(|_| MlsError::protocol("identity decoding"))?;
        if saved.version != IDENTITY_SNAPSHOT_VERSION {
            return Err(MlsError::protocol("unsupported identity snapshot version"));
        }
        let provider = OpenMlsRustCrypto::default();
        *provider
            .storage()
            .values
            .write()
            .map_err(|_| MlsError::SessionUnavailable)? = saved.storage.into_iter().collect();
        let group = match saved.group_id {
            Some(id) => Some(
                MlsGroup::load(provider.storage(), &GroupId::from_slice(&id))
                    .map_err(|_| MlsError::protocol("group state loading"))?
                    .ok_or_else(|| MlsError::protocol("missing group state"))?,
            ),
            None => None,
        };
        Ok(MlsClient {
            state: Mutex::new(State {
                provider,
                signer: saved.signer,
                credential: saved.credential,
                pq_signer: saved.pq_signer,
                pq_credential: saved.pq_credential,
                group,
            }),
        })
    }
}

const IDENTITY_SNAPSHOT_VERSION: u32 = 1;

fn default_snapshot_version() -> u32 {
    IDENTITY_SNAPSHOT_VERSION
}

#[derive(serde::Serialize)]
struct IdentitySnapshot<'a> {
    version: u32,
    group_id: Option<Vec<u8>>,
    signer: &'a SignatureKeyPair,
    credential: &'a CredentialWithKey,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pq_signer: Option<&'a SignatureKeyPair>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pq_credential: Option<&'a CredentialWithKey>,
    storage: Vec<(Vec<u8>, Vec<u8>)>,
}

#[derive(serde::Deserialize)]
struct SavedIdentity {
    #[serde(default = "default_snapshot_version")]
    version: u32,
    group_id: Option<Vec<u8>>,
    signer: SignatureKeyPair,
    credential: CredentialWithKey,
    #[serde(default)]
    pq_signer: Option<SignatureKeyPair>,
    #[serde(default)]
    pq_credential: Option<CredentialWithKey>,
    storage: Vec<(Vec<u8>, Vec<u8>)>,
}

#[derive(uniffi::Record)]
pub struct DeviceCredential {
    pub device_id: String,
    pub signature_key: Vec<u8>,
}

#[cfg(test)]
mod tests {
    use super::*;

    fn stored_key_packages(client: &MlsClient, package: &[u8]) -> bool {
        let MlsMessageBodyIn::KeyPackage(package) = decode(package).unwrap().extract() else {
            panic!("expected a KeyPackage");
        };
        let state = client.lock().unwrap();
        let package = package
            .validate(state.provider.crypto(), ProtocolVersion::Mls10)
            .unwrap();
        let reference = package.hash_ref(state.provider.crypto()).unwrap();
        let stored: Option<KeyPackageBundle> =
            state.provider.storage().key_package(&reference).unwrap();
        stored.is_some()
    }

    #[test]
    fn a_snapshot_as_large_as_a_full_group_restores() {
        let client = MlsClient::new(crate::new_id()).unwrap();
        client
            .lock()
            .unwrap()
            .provider
            .storage()
            .values
            .write()
            .unwrap()
            .insert(b"tree".to_vec(), vec![200; 1_600_000]);
        let storage_key = crate::generate_storage_key();
        let snapshot = client.export_state(storage_key.clone()).unwrap();
        assert!(snapshot.len() > 6 * 1024 * 1024);

        let restored = MlsClient::restore_state(snapshot, storage_key).unwrap();

        assert_eq!(
            restored.signature_key().unwrap(),
            client.signature_key().unwrap()
        );
    }

    #[test]
    fn invitation_for_another_device_reports_the_missing_key_package() {
        let inviter = MlsClient::new(crate::new_id()).unwrap();
        let recipient = MlsClient::new(crate::new_id()).unwrap();
        let other_device = MlsClient::new(crate::new_id()).unwrap();
        inviter.create_group(crate::new_id().into_bytes()).unwrap();
        let invitation = inviter
            .add_member(recipient.key_package().unwrap())
            .unwrap();
        assert!(matches!(
            other_device.join_group(invitation.welcome),
            Err(MlsError::Protocol { operation, .. }) if operation == "Welcome key package"
        ));
    }

    #[test]
    fn legacy_invitation_without_a_tree_has_a_specific_failure() {
        let original = MlsClient::new(crate::new_id()).unwrap();
        let friend = MlsClient::new(crate::new_id()).unwrap();
        let phone = MlsClient::new(crate::new_id()).unwrap();
        original.create_group(crate::new_id().into_bytes()).unwrap();
        let first = original.add_member(friend.key_package().unwrap()).unwrap();
        friend.join_group(first.welcome).unwrap();

        // Reproduce the old inviter directly with OpenMLS, bypassing the
        // repair in add_members.
        let mut state = friend.lock().unwrap();
        let State {
            provider,
            signer,
            group,
            ..
        } = &mut *state;
        let group = group.as_mut().unwrap();
        let old_config = MlsGroupJoinConfig::builder()
            .wire_format_policy(PURE_CIPHERTEXT_WIRE_FORMAT_POLICY)
            .build();
        group
            .set_configuration(provider.storage(), &old_config)
            .unwrap();
        let package = phone.key_package().unwrap();
        let MlsMessageBodyIn::KeyPackage(package) = decode(&package).unwrap().extract() else {
            panic!("expected a KeyPackage");
        };
        let package = package
            .validate(provider.crypto(), ProtocolVersion::Mls10)
            .unwrap();
        let (_, welcome, _) = group.add_members(provider, signer, &[package]).unwrap();
        let bytes = encode(&welcome).unwrap();
        // Matches the old classical Welcome framing in the API recovery test.
        assert_eq!(bytes.len(), 398);
        assert_eq!(&bytes[6..8], &[0x40, 152]);
        assert_eq!(&bytes[160..162], &[0x40, 236]);
        assert!(matches!(
            phone.join_group(bytes),
            Err(MlsError::Protocol { operation, .. }) if operation == "missing Welcome tree"
        ));
    }

    #[test]
    fn joining_through_a_last_resort_key_does_not_keep_its_private_key() {
        let bob = MlsClient::new("bob".into()).unwrap();
        let package = bob.last_resort_key_package().unwrap();
        assert!(stored_key_packages(&bob, &package));
        let alice = MlsClient::new("alice".into()).unwrap();
        alice.create_group(b"conversation".to_vec()).unwrap();
        bob.join_group(alice.add_member(package.clone()).unwrap().welcome)
            .unwrap();
        // The conversation snapshot must not carry the reusable init key.
        assert!(!stored_key_packages(&bob, &package));
    }

    #[test]
    fn identity_snapshot_writes_version_reads_legacy_unversioned_and_rejects_future_versions() {
        let key = crate::generate_storage_key();
        let client = MlsClient::new("alice".into()).unwrap();
        let exported = client.export_state(key.clone()).unwrap();
        let text = crate::open_local(exported, key.clone()).unwrap();
        let mut value: serde_json::Value = serde_json::from_str(&text).unwrap();
        assert_eq!(value["version"], IDENTITY_SNAPSHOT_VERSION);

        // Legacy unversioned snapshot (without `version`) still restores as v1.
        value.as_object_mut().unwrap().remove("version");
        let legacy_bytes = crate::seal_local(value.to_string(), key.clone()).unwrap();
        let restored = MlsClient::restore_state(legacy_bytes, key.clone()).unwrap();
        assert_eq!(
            restored.signature_key().unwrap(),
            client.signature_key().unwrap()
        );

        // Unknown future snapshot versions fail cleanly instead of mis-parsing.
        value["version"] = serde_json::json!(IDENTITY_SNAPSHOT_VERSION + 1);
        let future_bytes = crate::seal_local(value.to_string(), key.clone()).unwrap();
        assert!(matches!(
            MlsClient::restore_state(future_bytes, key),
            Err(MlsError::Protocol { operation, .. })
                if operation == "unsupported identity snapshot version"
        ));
    }
}
