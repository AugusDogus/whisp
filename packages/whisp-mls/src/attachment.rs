//! The age v1 file format supplies authenticated, bounded-memory streaming,
//! including truncation detection. Plaintext is published only after EOF verifies.
use crate::MlsError;
use age::{pq, secrecy::ExposeSecret, x25519};
use std::{
    fs::{self, File, OpenOptions},
    io::{self, Read, Write},
    path::Path,
};

// age authenticates 64 KiB chunks. Match IO buffers to avoid eight small reads
// or writes per chunk without holding an entire photo/video in memory.
const ATTACHMENT_BUFFER_SIZE: usize = 64 * 1024;

/// A parsed age secret key: hybrid post-quantum (`mlkem768x25519`) for new
/// keys, or legacy X25519 for existing local state and older senders.
enum AgeKey {
    Pq(pq::Identity),
    Legacy(x25519::Identity),
}

impl AgeKey {
    fn parse(key: &str) -> Result<Self, MlsError> {
        if let Ok(pq_id) = key.parse::<pq::Identity>() {
            return Ok(Self::Pq(pq_id));
        }
        if let Ok(legacy_id) = key.parse::<x25519::Identity>() {
            return Ok(Self::Legacy(legacy_id));
        }
        Err(MlsError::input(
            "storage key",
            "Expected an age post-quantum or X25519 identity.",
        ))
    }

    fn as_identity(&self) -> &dyn age::Identity {
        match self {
            Self::Pq(id) => id,
            Self::Legacy(id) => id,
        }
    }

    fn encryptor(&self, operation: &str) -> Result<age::Encryptor, MlsError> {
        match self {
            Self::Pq(id) => {
                let recipient = id.to_public();
                age::Encryptor::with_recipients(std::iter::once(&recipient as &dyn age::Recipient))
            }
            Self::Legacy(id) => {
                let recipient = id.to_public();
                age::Encryptor::with_recipients(std::iter::once(&recipient as &dyn age::Recipient))
            }
        }
        .map_err(|_| MlsError::protocol(operation))
    }
}

#[uniffi::export]
pub fn generate_storage_key() -> String {
    pq::Identity::generate()
        .to_string()
        .expose_secret()
        .to_string()
}

// Kept during rollout so 0.4.27 and Expo recipients (age 0.11) can still
// decrypt attachments; local storage keys already use age::pq::Identity.
#[allow(deprecated)]
fn generate_legacy_attachment_key() -> String {
    x25519::Identity::generate()
        .to_string()
        .expose_secret()
        .to_string()
}

pub(crate) fn seal(input: &[u8], key: &str) -> Result<Vec<u8>, MlsError> {
    let parsed = AgeKey::parse(key)?;
    let encryptor = parsed.encryptor("storage encryption setup")?;
    let mut out = Vec::new();
    let mut writer = encryptor
        .wrap_output(&mut out)
        .map_err(|_| MlsError::protocol("storage encryption"))?;
    writer
        .write_all(input)
        .map_err(|_| MlsError::protocol("storage encryption"))?;
    writer
        .finish()
        .map_err(|_| MlsError::protocol("storage encryption finalization"))?;
    Ok(out)
}

pub(crate) fn open(input: &[u8], key: &str) -> Result<Vec<u8>, MlsError> {
    let parsed = AgeKey::parse(key)?;
    let decryptor =
        age::Decryptor::new(input).map_err(|_| MlsError::protocol("storage decoding"))?;
    let mut reader = decryptor
        .decrypt(std::iter::once(parsed.as_identity()))
        .map_err(|_| MlsError::protocol("storage authentication"))?;
    let mut out = Vec::new();
    reader
        .read_to_end(&mut out)
        .map_err(|_| MlsError::protocol("storage authentication"))?;
    Ok(out)
}

fn output(path: &str) -> io::Result<File> {
    let mut options = OpenOptions::new();
    options.write(true).create_new(true);
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        options.mode(0o600);
    }
    options.open(path)
}

/// Creates a new ciphertext file. The returned key belongs only inside MLS ciphertext.
/// Keeps X25519 attachment recipients during the rollout while clients adopt
/// `age::pq` decryption; `encrypt_attachment_pq_sync` seals with `mlkem768x25519`.
pub fn encrypt_attachment_sync(
    input_path: String,
    output_path: String,
) -> Result<String, MlsError> {
    encrypt_attachment_with_key(input_path, output_path, generate_legacy_attachment_key())
}

/// Creates a new ciphertext file sealed to a hybrid post-quantum `mlkem768x25519` key.
pub fn encrypt_attachment_pq_sync(
    input_path: String,
    output_path: String,
) -> Result<String, MlsError> {
    encrypt_attachment_with_key(input_path, output_path, generate_storage_key())
}

pub(crate) fn is_pq_key(key: &str) -> bool {
    key.starts_with("AGE-SECRET-KEY-PQ-1")
}

/// Streams a post-quantum attachment ciphertext directly into a legacy X25519
/// ciphertext in memory (never writing plaintext to disk) when a send includes
/// a recipient on a pre-0.4.28 build that only decrypts X25519 attachments.
pub(crate) fn reencrypt_attachment_legacy_sync(
    input_path: String,
    pq_key: &str,
    output_path: String,
) -> Result<String, MlsError> {
    let source = AgeKey::parse(pq_key)?;
    let legacy_key = generate_legacy_attachment_key();
    let target = AgeKey::parse(&legacy_key)?;
    let input = File::open(input_path).map_err(|_| MlsError::protocol("attachment read"))?;
    let decryptor =
        age::Decryptor::new_buffered(io::BufReader::with_capacity(ATTACHMENT_BUFFER_SIZE, input))
            .map_err(|_| MlsError::protocol("attachment decoding"))?;
    let mut reader = decryptor
        .decrypt(std::iter::once(source.as_identity()))
        .map_err(|_| MlsError::protocol("attachment authentication"))?;
    let mut out =
        output(&output_path).map_err(|_| MlsError::protocol("attachment output creation"))?;
    let result = (|| {
        let encryptor = target.encryptor("attachment encryption setup")?;
        let mut writer = encryptor
            .wrap_output(&mut out)
            .map_err(|_| MlsError::protocol("attachment encryption"))?;
        io::copy(&mut reader, &mut writer)
            .map_err(|_| MlsError::protocol("attachment encryption"))?;
        writer
            .finish()
            .map_err(|_| MlsError::protocol("attachment encryption finalization"))?;
        out.sync_all()
            .map_err(|_| MlsError::protocol("attachment flush"))?;
        Ok(legacy_key)
    })();
    if result.is_err() {
        let _ = fs::remove_file(output_path);
    }
    result
}

fn encrypt_attachment_with_key(
    input_path: String,
    output_path: String,
    key: String,
) -> Result<String, MlsError> {
    let parsed = AgeKey::parse(&key)?;
    let mut input = io::BufReader::with_capacity(
        ATTACHMENT_BUFFER_SIZE,
        File::open(input_path).map_err(|_| MlsError::protocol("attachment read"))?,
    );
    let mut out =
        output(&output_path).map_err(|_| MlsError::protocol("attachment output creation"))?;
    let result = (|| {
        let encryptor = parsed.encryptor("attachment encryption setup")?;
        let mut writer = encryptor
            .wrap_output(&mut out)
            .map_err(|_| MlsError::protocol("attachment encryption"))?;
        io::copy(&mut input, &mut writer)
            .map_err(|_| MlsError::protocol("attachment encryption"))?;
        writer
            .finish()
            .map_err(|_| MlsError::protocol("attachment encryption finalization"))?;
        out.sync_all()
            .map_err(|_| MlsError::protocol("attachment flush"))?;
        Ok(key)
    })();
    if result.is_err() {
        let _ = fs::remove_file(output_path);
    }
    result
}

pub fn decrypt_attachment_sync(
    input_path: String,
    output_path: String,
    key: String,
) -> Result<(), MlsError> {
    let input = File::open(input_path).map_err(|_| MlsError::protocol("attachment read"))?;
    decrypt_into(
        io::BufReader::with_capacity(ATTACHMENT_BUFFER_SIZE, input),
        output_path,
        &key,
    )
}

/// `decrypt_attachment_sync` for ciphertext already in memory (a prefetched
/// download), without writing it to disk and reading it back first.
pub fn decrypt_attachment_bytes_sync(
    ciphertext: &[u8],
    output_path: String,
    key: String,
) -> Result<(), MlsError> {
    decrypt_into(ciphertext, output_path, &key)
}

/// `decrypt_attachment_sync` for ciphertext read from `input` as it arrives
/// (a download in progress), so the ciphertext never touches disk. Rust
/// callers only. An `input` error fails the decryption like a modified chunk.
pub fn decrypt_attachment_reader_sync(
    input: impl Read,
    output_path: String,
    key: String,
) -> Result<(), MlsError> {
    decrypt_into(
        io::BufReader::with_capacity(ATTACHMENT_BUFFER_SIZE, input),
        output_path,
        &key,
    )
}

/// Plaintext is a display copy, purged at launch and replaceable by opening
/// the whisp again, so it is published by rename without a device flush.
fn decrypt_into(input: impl io::BufRead, output_path: String, key: &str) -> Result<(), MlsError> {
    let parsed = AgeKey::parse(key)?;
    if Path::new(&output_path).exists() {
        return Err(MlsError::input(
            "output path",
            "Use a new private temporary file.",
        ));
    }
    let decryptor = age::Decryptor::new_buffered(input)
        .map_err(|_| MlsError::protocol("attachment decoding"))?;
    let mut reader = decryptor
        .decrypt(std::iter::once(parsed.as_identity()))
        .map_err(|_| MlsError::protocol("attachment authentication"))?;
    let temporary = format!("{output_path}.partial");
    let mut out = io::BufWriter::with_capacity(
        ATTACHMENT_BUFFER_SIZE,
        output(&temporary).map_err(|_| MlsError::protocol("temporary attachment creation"))?,
    );
    let result = (|| {
        // age rejects modified chunks, reordered chunks, and a missing final chunk.
        io::copy(&mut reader, &mut out)
            .map_err(|_| MlsError::protocol("attachment authentication"))?;
        out.flush()
            .map_err(|_| MlsError::protocol("decrypted attachment flush"))?;
        fs::rename(&temporary, output_path)
            .map_err(|_| MlsError::protocol("decrypted attachment publication"))?;
        Ok(())
    })();
    if result.is_err() {
        let _ = fs::remove_file(temporary);
    }
    result
}

#[uniffi::export(async_runtime = "tokio")]
pub async fn encrypt_attachment(
    input_path: String,
    output_path: String,
) -> Result<String, MlsError> {
    tokio::task::spawn_blocking(move || encrypt_attachment_sync(input_path, output_path))
        .await
        .map_err(|_| MlsError::protocol("attachment worker"))?
}

#[uniffi::export(async_runtime = "tokio")]
pub async fn decrypt_attachment(
    input_path: String,
    output_path: String,
    key: String,
) -> Result<(), MlsError> {
    tokio::task::spawn_blocking(move || decrypt_attachment_sync(input_path, output_path, key))
        .await
        .map_err(|_| MlsError::protocol("attachment worker"))?
}

/// Async `decrypt_attachment_bytes_sync`.
pub async fn decrypt_attachment_bytes(
    ciphertext: Vec<u8>,
    output_path: String,
    key: String,
) -> Result<(), MlsError> {
    tokio::task::spawn_blocking(move || {
        decrypt_attachment_bytes_sync(&ciphertext, output_path, key)
    })
    .await
    .map_err(|_| MlsError::protocol("attachment worker"))?
}

#[uniffi::export]
pub fn encode_base64(bytes: Vec<u8>) -> String {
    use base64::Engine;
    base64::engine::general_purpose::STANDARD.encode(bytes)
}
#[uniffi::export]
pub fn decode_base64(text: String) -> Result<Vec<u8>, MlsError> {
    use base64::Engine;
    base64::engine::general_purpose::STANDARD
        .decode(text)
        .map_err(|_| MlsError::input("base64", "Invalid binary encoding."))
}
#[uniffi::export]
pub fn utf8_encode(text: String) -> Vec<u8> {
    text.into_bytes()
}
#[uniffi::export]
pub fn utf8_decode(bytes: Vec<u8>) -> Result<String, MlsError> {
    String::from_utf8(bytes).map_err(|_| MlsError::input("UTF-8", "Invalid text encoding."))
}
#[uniffi::export]
pub fn new_id() -> String {
    uuid::Uuid::new_v4().to_string()
}
#[uniffi::export]
pub fn seal_local(text: String, key: String) -> Result<Vec<u8>, MlsError> {
    seal(text.as_bytes(), &key)
}
#[uniffi::export]
pub fn open_local(bytes: Vec<u8>, key: String) -> Result<String, MlsError> {
    utf8_decode(open(&bytes, &key)?)
}

/// Durable replacement: flush file contents, rename atomically, then flush the
/// directory before publishing public keys or accepting an MLS log position.
#[uniffi::export]
pub fn write_private_file(path: String, text: String) -> Result<(), MlsError> {
    write_private_files(vec![(path, text)])
}

/// `write_private_file` for several files: each is flushed and renamed into
/// place, then each distinct directory is flushed once, so the whole batch is
/// durable when this returns. A failure leaves earlier files in place (as
/// separate calls would) and removes the failed file's temporary copy.
pub fn write_private_files(files: Vec<(String, String)>) -> Result<(), MlsError> {
    let mut directories: Vec<std::path::PathBuf> = Vec::new();
    for (path, text) in files {
        replace_flushed(&path, &text)?;
        if let Some(parent) = Path::new(&path).parent()
            && !directories.iter().any(|known| known == parent)
        {
            directories.push(parent.to_path_buf());
        }
    }
    for directory in directories {
        File::open(directory)
            .and_then(|directory| directory.sync_all())
            .map_err(|_| MlsError::protocol("private state directory flush"))?;
    }
    Ok(())
}

/// `write_private_file` for a disposable cache: the same private temporary
/// file and atomic rename, without flushing to stable storage. After a crash
/// the file may be old, missing or unreadable, so its reader must treat any
/// of those as a cache miss. Rust callers only.
pub fn write_disposable_private_file(path: String, text: String) -> Result<(), MlsError> {
    replace(&path, &text, Durability::Disposable)
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum Durability {
    Flushed,
    Disposable,
}

fn replace_flushed(path: &str, text: &str) -> Result<(), MlsError> {
    replace(path, text, Durability::Flushed)
}

fn replace(path: &str, text: &str, durability: Durability) -> Result<(), MlsError> {
    let temporary = format!("{path}.{}.tmp", uuid::Uuid::new_v4());
    let mut file = output(&temporary).map_err(|_| MlsError::protocol("private state creation"))?;
    let result = (|| {
        file.write_all(text.as_bytes())
            .map_err(|_| MlsError::protocol("private state write"))?;
        if durability == Durability::Flushed {
            file.sync_all()
                .map_err(|_| MlsError::protocol("private state flush"))?;
        }
        fs::rename(&temporary, path).map_err(|_| MlsError::protocol("private state replacement"))
    })();
    if result.is_err() {
        let _ = fs::remove_file(temporary);
    }
    result
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn storage_keys_are_post_quantum_and_legacy_keys_remain_readable() {
        let pq_key = generate_storage_key();
        assert!(pq_key.starts_with("AGE-SECRET-KEY-PQ-1"));
        let sealed_pq = seal(b"secret state", &pq_key).unwrap();
        assert_eq!(open(&sealed_pq, &pq_key).unwrap(), b"secret state");

        let legacy_key = generate_legacy_attachment_key();
        assert!(legacy_key.starts_with("AGE-SECRET-KEY-1"));
        let sealed_legacy = seal(b"legacy state", &legacy_key).unwrap();
        assert_eq!(open(&sealed_legacy, &legacy_key).unwrap(), b"legacy state");
    }

    #[test]
    fn pq_and_legacy_attachments_roundtrip() {
        let dir = std::env::temp_dir().join(format!("whisp-age-{}", crate::new_id()));
        fs::create_dir_all(&dir).unwrap();
        let src = dir.join("plain.bin");
        let payload = vec![0x5a; 100_000];
        fs::write(&src, &payload).unwrap();

        let pq_ct = dir.join("pq.age");
        let pq_out = dir.join("pq.plain");
        let pq_key = encrypt_attachment_pq_sync(
            src.to_string_lossy().into_owned(),
            pq_ct.to_string_lossy().into_owned(),
        )
        .unwrap();
        assert!(pq_key.starts_with("AGE-SECRET-KEY-PQ-1"));
        decrypt_attachment_sync(
            pq_ct.to_string_lossy().into_owned(),
            pq_out.to_string_lossy().into_owned(),
            pq_key,
        )
        .unwrap();
        assert_eq!(fs::read(&pq_out).unwrap(), payload);

        let legacy_ct = dir.join("legacy.age");
        let legacy_out = dir.join("legacy.plain");
        let legacy_key = encrypt_attachment_sync(
            src.to_string_lossy().into_owned(),
            legacy_ct.to_string_lossy().into_owned(),
        )
        .unwrap();
        assert!(legacy_key.starts_with("AGE-SECRET-KEY-1"));
        decrypt_attachment_sync(
            legacy_ct.to_string_lossy().into_owned(),
            legacy_out.to_string_lossy().into_owned(),
            legacy_key,
        )
        .unwrap();
        assert_eq!(fs::read(&legacy_out).unwrap(), payload);

        let rewrapped_ct = dir.join("rewrapped.age");
        let rewrapped_out = dir.join("rewrapped.plain");
        let pq_key2 = encrypt_attachment_pq_sync(
            src.to_string_lossy().into_owned(),
            dir.join("pq2.age").to_string_lossy().into_owned(),
        )
        .unwrap();
        let rewrapped_key = reencrypt_attachment_legacy_sync(
            dir.join("pq2.age").to_string_lossy().into_owned(),
            &pq_key2,
            rewrapped_ct.to_string_lossy().into_owned(),
        )
        .unwrap();
        assert!(rewrapped_key.starts_with("AGE-SECRET-KEY-1"));
        decrypt_attachment_sync(
            rewrapped_ct.to_string_lossy().into_owned(),
            rewrapped_out.to_string_lossy().into_owned(),
            rewrapped_key,
        )
        .unwrap();
        assert_eq!(fs::read(&rewrapped_out).unwrap(), payload);

        let _ = fs::remove_dir_all(dir);
    }
}
