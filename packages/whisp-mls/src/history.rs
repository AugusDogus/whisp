//! Independent, device-addressed History receipts. History never handles a media
//! key or an MLS ratchet. The original signature stays *inside* the encryption:
//! a public signature over a single bit would reveal which value was signed.
use crate::{
    MlsClient, MlsError, attachment,
    conversation::{self, Member},
    decode_base64, encode_base64, write_private_file,
};
use openmls_rust_crypto::OpenMlsRustCrypto;
use openmls_traits::{
    OpenMlsProvider,
    crypto::OpenMlsCrypto,
    random::OpenMlsRand,
    types::{Ciphersuite, HpkeCiphertext, HpkeKeyPair, SignatureScheme},
};
use serde::{Deserialize, Serialize};
use std::{fs, path::Path};
use zeroize::Zeroizing;

const SUITE: Ciphersuite = Ciphersuite::MLS_128_MLKEM768X25519_AES128GCM_SHA256_Ed25519;
const INFO: &[u8] = b"whisp.history.v1";
const KEM_BYTES: usize = 1120;

#[derive(Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PublicKey {
    public_key: String,
    signature: String,
}

#[derive(Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Target {
    #[serde(flatten)]
    identity: Member,
    receipt_key: PublicKey,
}

#[derive(Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct Copy {
    device_id: String,
    ciphertext: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Envelope {
    pub ciphertext: String,
    pub sender_device_id: String,
    pub signature_key: String,
}

fn certificate(user: &str, device: &str, public: &str) -> Result<Vec<u8>, MlsError> {
    serde_json::to_vec(&("whisp.history.key.v1", user, device, public))
        .map_err(|_| MlsError::protocol("receipt certificate encoding"))
}

fn keypair(seed: &[u8]) -> Result<HpkeKeyPair, MlsError> {
    if seed.len() != 32 {
        return Err(MlsError::protocol("receipt seed length"));
    }
    OpenMlsRustCrypto::default()
        .crypto()
        .derive_hpke_keypair(SUITE.hpke_config(), seed)
        .map_err(|_| MlsError::protocol("receipt key generation"))
}

/// The device lease serializes first registration with sends and reset. Never
/// replace a damaged key, since the registered public key is immutable.
pub fn register(
    root: &str,
    storage_key: &str,
    user: &str,
    device: &str,
    identity: &MlsClient,
) -> Result<PublicKey, MlsError> {
    let path = Path::new(root).join("history-v1.age");
    let seed = match fs::read_to_string(&path) {
        Ok(data) => Zeroizing::new(attachment::open(&decode_base64(data)?, storage_key)?),
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => {
            let seed = Zeroizing::new(
                OpenMlsRustCrypto::default()
                    .rand()
                    .random_vec(32)
                    .map_err(|_| MlsError::protocol("receipt key randomness"))?,
            );
            write_private_file(
                path.to_string_lossy().into_owned(),
                encode_base64(attachment::seal(&seed, storage_key)?),
            )?;
            seed
        }
        Err(_) => return Err(MlsError::protocol("receipt key read")),
    };
    let public_key = encode_base64(keypair(&seed)?.public);
    let signature =
        encode_base64(identity.sign_receipt(&certificate(user, device, &public_key)?)?);
    Ok(PublicKey {
        public_key,
        signature,
    })
}

pub struct Reader(HpkeKeyPair);
impl Reader {
    pub fn load(root: &str, storage_key: &str) -> Result<Self, MlsError> {
        let data = fs::read_to_string(Path::new(root).join("history-v1.age"))
            .map_err(|_| MlsError::protocol("receipt key read"))?;
        Ok(Self(keypair(&Zeroizing::new(attachment::open(
            &decode_base64(data)?,
            storage_key,
        )?))?))
    }

    pub fn open(
        &self,
        root: &str,
        device: &str,
        receipt: &Receipt<'_>,
        envelope: &Envelope,
    ) -> Result<Verified, MlsError> {
        let bytes = decode_base64(envelope.ciphertext.clone())?;
        if bytes.len() != KEM_BYTES + 81 {
            return Err(MlsError::protocol("receipt size"));
        }
        let (kem, body) = bytes.split_at(KEM_BYTES);
        let sealed = HpkeCiphertext {
            kem_output: kem.into(),
            ciphertext: body.into(),
        };
        let provider = OpenMlsRustCrypto::default();
        let plain = Zeroizing::new(
            provider
                .crypto()
                .hpke_open(
                    SUITE.hpke_config(),
                    &sealed,
                    &self.0.private,
                    INFO,
                    device.as_bytes(),
                )
                .map_err(|_| MlsError::protocol("receipt decryption"))?,
        );
        if plain.len() != 65 || plain[0] > 1 {
            return Err(MlsError::protocol("receipt encoding"));
        }
        let signer = Member {
            device_id: envelope.sender_device_id.clone(),
            user_id: receipt.sender.to_owned(),
            signature_key: envelope.signature_key.clone(),
        };
        verify(
            root,
            &signer,
            &receipt.statement(&signer.device_id, plain[0])?,
            &plain[1..],
        )?;
        Ok(Verified(plain))
    }
}

fn verify(root: &str, identity: &Member, message: &[u8], signature: &[u8]) -> Result<(), MlsError> {
    let public = decode_base64(identity.signature_key.clone())?;
    if public.len() != 32 || signature.len() != 64 {
        return Err(MlsError::protocol("receipt signature size"));
    }
    OpenMlsRustCrypto::default()
        .crypto()
        .verify_signature(SignatureScheme::ED25519, message, &public, signature)
        .map_err(|_| MlsError::protocol("receipt signature verification"))?;
    conversation::pin(
        root,
        std::slice::from_ref(identity),
        crate::MlsCiphersuite::Classical,
    )
}

pub struct Receipt<'a> {
    pub delivery: &'a str,
    pub sender: &'a str,
    pub recipient: &'a str,
}

impl Receipt<'_> {
    fn statement(&self, device: &str, kind: u8) -> Result<Vec<u8>, MlsError> {
        serde_json::to_vec(&(
            "whisp.history.receipt.v1",
            self.delivery,
            self.sender,
            self.recipient,
            device,
            kind,
        ))
        .map_err(|_| MlsError::protocol("receipt encoding"))
    }

    pub fn sign(
        &self,
        client: &MlsClient,
        device: &str,
        video: bool,
    ) -> Result<Verified, MlsError> {
        let mut plain = Zeroizing::new(vec![u8::from(video)]);
        plain.extend(client.sign_receipt(&self.statement(device, u8::from(video))?)?);
        Ok(Verified(plain))
    }
}

pub struct Verified(Zeroizing<Vec<u8>>);
impl Verified {
    pub fn video(&self) -> bool {
        self.0[0] == 1
    }

    pub fn seal(&self, root: &str, target: &Target) -> Result<String, MlsError> {
        let identity = &target.identity;
        let key = &target.receipt_key;
        verify(
            root,
            identity,
            &certificate(&identity.user_id, &identity.device_id, &key.public_key)?,
            &decode_base64(key.signature.clone())?,
        )?;
        let public = decode_base64(key.public_key.clone())?;
        if public.len() != 1216 {
            return Err(MlsError::protocol("receipt public key size"));
        }
        let sealed = OpenMlsRustCrypto::default()
            .crypto()
            .hpke_seal(
                SUITE.hpke_config(),
                &public,
                INFO,
                identity.device_id.as_bytes(),
                &self.0,
            )
            .map_err(|_| MlsError::protocol("receipt encryption"))?;
        Ok(encode_base64(
            [sealed.kem_output.as_slice(), sealed.ciphertext.as_slice()].concat(),
        ))
    }
}

impl Target {
    pub fn device(&self) -> &str {
        &self.identity.device_id
    }
    pub fn user(&self) -> &str {
        &self.identity.user_id
    }
}

impl Receipt<'_> {
    pub(crate) fn copies(
        &self,
        root: &str,
        identity: &MlsClient,
        device: &str,
        video: bool,
        targets: &[Target],
    ) -> Result<Vec<Copy>, MlsError> {
        let signed = self.sign(identity, device, video)?;
        targets
            .iter()
            .filter(|t| t.user() == self.sender || t.user() == self.recipient)
            .map(|t| {
                Ok(Copy {
                    device_id: t.device().to_owned(),
                    ciphertext: signed.seal(root, t)?,
                })
            })
            .collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    fn phone(root: &str, user: &str) -> (MlsClient, Target, Reader) {
        let device_id = crate::new_id();
        let path = format!("{root}/{device_id}");
        fs::create_dir_all(&path).unwrap();
        let identity = MlsClient::new(device_id.clone()).unwrap();
        let storage = crate::generate_storage_key();
        let key = register(&path, &storage, user, &device_id, &identity).unwrap();
        let reader = Reader::load(&path, &storage).unwrap();
        let target = Target {
            identity: Member {
                user_id: user.into(),
                device_id,
                signature_key: encode_base64(identity.signature_key().unwrap()),
            },
            receipt_key: key,
        };
        (identity, target, reader)
    }
    #[test]
    fn receipt_is_authenticated_and_rewraps_without_media_or_original_device() {
        let path = std::env::temp_dir().join(crate::new_id());
        let root = path.to_str().unwrap();
        let (sender, a, _) = phone(root, "alice");
        let (_, b, bob) = phone(root, "bob");
        let (_, mut c, tablet) = phone(root, "bob");
        let receipt = Receipt {
            delivery: "first",
            sender: "alice",
            recipient: "bob",
        };
        assert_eq!(a.receipt_key.public_key.len(), 1624);
        for video in [false, true] {
            let signed = receipt.sign(&sender, a.device(), video).unwrap();
            let mut envelope = Envelope {
                sender_device_id: a.device().to_owned(),
                signature_key: a.identity.signature_key.clone(),
                ciphertext: signed.seal(root, &b).unwrap(),
            };
            assert_eq!(envelope.ciphertext.len(), 1604);
            assert!(tablet.open(root, c.device(), &receipt, &envelope).is_err());
            assert!(
                bob.open(
                    root,
                    b.device(),
                    &Receipt {
                        delivery: "second",
                        ..receipt
                    },
                    &envelope
                )
                .is_err()
            );
            assert!(
                bob.open(
                    root,
                    b.device(),
                    &Receipt {
                        recipient: "other",
                        ..receipt
                    },
                    &envelope
                )
                .is_err()
            );
            let original = bob.open(root, b.device(), &receipt, &envelope).unwrap();
            assert_eq!(original.video(), video);
            envelope.ciphertext = original.seal(root, &c).unwrap();
            assert_eq!(
                tablet
                    .open(root, c.device(), &receipt, &envelope)
                    .unwrap()
                    .video(),
                video
            );
            let mut bytes = decode_base64(envelope.ciphertext).unwrap();
            bytes[1150] ^= 1;
            envelope.ciphertext = encode_base64(bytes);
            assert!(tablet.open(root, c.device(), &receipt, &envelope).is_err());
        }
        c.receipt_key = b.receipt_key;
        assert!(
            receipt
                .sign(&sender, a.device(), true)
                .unwrap()
                .seal(root, &c)
                .is_err()
        );
        fs::remove_dir_all(path).unwrap();
    }
}
