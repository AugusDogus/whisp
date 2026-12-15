//! The age v1 file format supplies authenticated, bounded-memory streaming,
//! including truncation detection. Plaintext is published only after EOF verifies.
use crate::MlsError;
use age::{secrecy::ExposeSecret, x25519};
use std::{
    fs::{self, File, OpenOptions},
    io::{self, Read, Write},
    path::Path,
};

// age authenticates 64 KiB chunks. Match IO buffers to avoid eight small reads
// or writes per chunk without holding an entire photo/video in memory.
const ATTACHMENT_BUFFER_SIZE: usize = 64 * 1024;

#[uniffi::export]
pub fn generate_storage_key() -> String {
    x25519::Identity::generate()
        .to_string()
        .expose_secret()
        .to_string()
}

pub(crate) fn seal(input: &[u8], key: &str) -> Result<Vec<u8>, MlsError> {
    let identity = identity(key)?;
    let recipient = identity.to_public();
    let encryptor =
        age::Encryptor::with_recipients(std::iter::once(&recipient as &dyn age::Recipient))
            .map_err(|_| MlsError::protocol("storage encryption setup"))?;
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
    let identity = identity(key)?;
    let decryptor =
        age::Decryptor::new(input).map_err(|_| MlsError::protocol("storage decoding"))?;
    let mut reader = decryptor
        .decrypt(std::iter::once(&identity as &dyn age::Identity))
        .map_err(|_| MlsError::protocol("storage authentication"))?;
    let mut out = Vec::new();
    reader
        .read_to_end(&mut out)
        .map_err(|_| MlsError::protocol("storage authentication"))?;
    Ok(out)
}

fn identity(key: &str) -> Result<x25519::Identity, MlsError> {
    key.parse()
        .map_err(|_| MlsError::input("storage key", "Expected an age X25519 identity."))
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
pub fn encrypt_attachment_sync(
    input_path: String,
    output_path: String,
) -> Result<String, MlsError> {
    let key = generate_storage_key();
    let identity = identity(&key)?;
    let recipient = identity.to_public();
    let mut input = io::BufReader::with_capacity(
        ATTACHMENT_BUFFER_SIZE,
        File::open(input_path).map_err(|_| MlsError::protocol("attachment read"))?,
    );
    let mut out =
        output(&output_path).map_err(|_| MlsError::protocol("attachment output creation"))?;
    let result = (|| {
        let encryptor =
            age::Encryptor::with_recipients(std::iter::once(&recipient as &dyn age::Recipient))
                .map_err(|_| MlsError::protocol("attachment encryption setup"))?;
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
    let identity = identity(key)?;
    if Path::new(&output_path).exists() {
        return Err(MlsError::input(
            "output path",
            "Use a new private temporary file.",
        ));
    }
    let decryptor = age::Decryptor::new_buffered(input)
        .map_err(|_| MlsError::protocol("attachment decoding"))?;
    let mut reader = decryptor
        .decrypt(std::iter::once(&identity as &dyn age::Identity))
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
