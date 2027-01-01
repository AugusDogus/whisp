//! Durable checkpoints, persisted before network side effects. Platform workers own
//! compression and background transfers; neither needs a running JavaScript VM.
use crate::{
    MlsError,
    conversation::{self, Descriptor},
    device_lock::DeviceLease,
    send_api::{Api, SendConfig},
    *,
};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use std::{
    fs,
    io::Write,
    path::{Path, PathBuf},
};

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
struct Input {
    id: String,
    device_id: String,
    source: String,
    kind: MediaKind,
    recipients: Vec<String>,
    group_id: Option<String>,
}
#[derive(Deserialize, Serialize)]
#[serde(tag = "stage", rename_all = "camelCase")]
enum Phase {
    Compress,
    Encrypt,
    Publish {
        descriptor: Descriptor,
        #[serde(default)]
        finalized: bool,
    },
    // No transfer has been handed to a platform worker yet. Retried transfers
    // use Authorize, whose status check reconciles ambiguous upload outcomes.
    AuthorizeFresh,
    Authorize,
    Upload {
        url: String,
    },
    Confirm,
    Sent,
    Failed {
        message: String,
        #[serde(default)]
        reason: SendReason,
    },
}
#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
struct Job {
    created_at: u64,
    #[serde(default)]
    failure: Option<SendFailure>,
    id: String,
    kind: MediaKind,
    recipients: Vec<String>,
    group_id: Option<String>,
    phase: Phase,
    /// Direct recipients who could not receive encrypted whisps when the upload
    /// was sealed (for example, friends who had not upgraded). They are skipped.
    #[serde(default)]
    undelivered: Vec<String>,
    /// True when the send includes a pre-CNSA recipient and uploads the
    /// X25519-encrypted compatibility copy (`ciphertext.legacy.age`) instead of
    /// the post-quantum ciphertext (`ciphertext.age`).
    #[serde(default)]
    legacy_ciphertext: bool,
}
#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct PreparedEncryption {
    conversation_id: String,
    ciphersuite: u16,
}
#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Conversation {
    id: String,
    #[serde(default)]
    recipient_id: Option<String>,
    receipt_id: Option<String>,
    // Servers without partial delivery send to every conversation.
    #[serde(default = "ready_by_default")]
    ready: bool,
}
fn ready_by_default() -> bool {
    true
}
#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Prepared {
    conversations: Vec<Conversation>,
    #[serde(default)]
    encryption: Vec<PreparedEncryption>,
    #[serde(default)]
    receipt_targets: Vec<history::Target>,
    #[serde(default)]
    device_identity_validated: bool,
    #[serde(default)]
    supports_atomic_begin: bool,
    #[serde(default)]
    supports_application_publish: bool,
    #[serde(default)]
    supports_partial_delivery: bool,
}
/// Caller holds the device lease across preparation and publication.
fn prepare(c: &SendConfig, api: &Api, job: &Job) -> Result<(Prepared, MlsClient), MlsError> {
    check_device(c)?;
    let identity_path = Path::new(&c.root).join("identity.age");
    let identity = MlsClient::restore_state(
        decode_base64(
            fs::read_to_string(&identity_path)
                .map_err(|_| MlsError::protocol("send identity read"))?,
        )?,
        c.storage_key.clone(),
    )?;
    if identity.ensure_pq_signer()? {
        write_private_file(
            identity_path.to_string_lossy().into_owned(),
            encode_base64(identity.export_state(c.storage_key.clone())?),
        )?;
    }
    let signature_key = encode_base64(identity.signature_key()?);
    let pq_signature_key = identity.pq_signature_key()?.map(encode_base64);
    let mut input = json!({"deviceId":c.device_id,"draftId":job.id,"signatureKey":signature_key});
    if let Some(pq_key) = &pq_signature_key {
        input["pqSignatureKey"] = json!(pq_key);
    }
    if let Some(group) = &job.group_id {
        input["groupId"] = json!(group);
    } else {
        input["recipients"] = json!(job.recipients);
        input["receiptKey"] = json!(history::register(
            &c.root,
            &c.storage_key,
            &c.user_id,
            &c.device_id,
            &identity
        )?);
    }
    let mut register_input = json!({"deviceId":c.device_id,"signatureKey":signature_key});
    if let Some(pq_key) = &pq_signature_key {
        register_input["pqSignatureKey"] = json!(pq_key);
    }
    let prepared: Prepared = match api.call("prepare", true, input.clone()) {
        // Older servers ignore signatureKey. Unregistered devices need
        // the former registration sequence; revocations still fail.
        Err(MlsError::Request { status: 412, .. }) => {
            api.call::<Value>("register", true, register_input.clone())?;
            api.call("prepare", true, input)?
        }
        result => result?,
    };
    if !prepared.device_identity_validated {
        // Old prepare responses do not validate the supplied key. Keep
        // the former identity check before publishing any descriptor.
        api.call::<Value>("register", true, register_input)?;
    }
    Ok((prepared, identity))
}
fn directory(c: &SendConfig, id: &str) -> Result<PathBuf, MlsError> {
    uuid::Uuid::parse_str(id).map_err(|_| MlsError::protocol("send job ID validation"))?;
    Ok(Path::new(&c.root).join("sends").join(id))
}
/// Whether a send of this whisp is still queued on this device.
pub(crate) fn job_exists(c: &SendConfig, id: &str) -> bool {
    directory(c, id).is_ok_and(|dir| dir.join("job.age").exists())
}
fn save(c: &SendConfig, job: &Job) -> Result<(), MlsError> {
    write_private_file(
        directory(c, &job.id)?
            .join("job.age")
            .to_string_lossy()
            .into_owned(),
        encode_base64(seal_local(
            serde_json::to_string(job).map_err(|_| MlsError::protocol("send journal encoding"))?,
            c.storage_key.clone(),
        )?),
    )
}
fn read(c: &SendConfig, id: &str) -> Result<Job, MlsError> {
    let data = fs::read_to_string(directory(c, id)?.join("job.age"))
        .map_err(|_| MlsError::protocol("send journal read"))?;
    serde_json::from_str(&open_local(decode_base64(data)?, c.storage_key.clone())?)
        .map_err(|_| MlsError::protocol("send journal validation"))
}
fn check_device(c: &SendConfig) -> Result<(), MlsError> {
    #[derive(Deserialize)]
    #[serde(rename_all = "camelCase")]
    struct Manifest {
        device_id: String,
    }
    let data = fs::read_to_string(Path::new(&c.root).join("device.json"))
        .map_err(|_| MlsError::protocol("send device manifest read"))?;
    let manifest: Manifest = serde_json::from_str(&data)
        .map_err(|_| MlsError::protocol("send device manifest decoding"))?;
    if manifest.device_id != c.device_id {
        return Err(MlsError::protocol("send device identity changed"));
    }
    Ok(())
}
fn remove(path: &Path) -> Result<(), MlsError> {
    match fs::remove_file(path) {
        Ok(()) => Ok(()),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(()),
        Err(_) => Err(MlsError::protocol("send media cleanup")),
    }
}
fn cleanup(dir: &Path) -> Result<(), MlsError> {
    for name in [
        "source",
        "compressed",
        "compressed.partial",
        "ciphertext.age",
        "ciphertext.legacy.age",
        "multipart",
    ] {
        remove(&dir.join(name))?;
    }
    Ok(())
}

fn upload_ciphertext(dir: &Path, job: &Job) -> PathBuf {
    dir.join(if job.legacy_ciphertext {
        "ciphertext.legacy.age"
    } else {
        "ciphertext.age"
    })
}
#[uniffi::export]
pub fn enqueue_send_job(config: String, input: String) -> Result<String, MlsError> {
    let c = SendConfig::parse(&config)?;
    let input: Input =
        serde_json::from_str(&input).map_err(|_| MlsError::protocol("send input decoding"))?;
    if input.recipients.len() > 100
        || (input.group_id.is_none() && input.recipients.is_empty())
        || !Path::new(&input.source).is_file()
    {
        return Err(MlsError::protocol("send input validation"));
    }
    if input.device_id != c.device_id {
        return Err(MlsError::protocol("send account changed before enqueue"));
    }
    let dir = directory(&c, &input.id)?;
    fs::create_dir_all(Path::new(&c.root).join("sends"))
        .map_err(|_| MlsError::protocol("send queue creation"))?;
    let _job = DeviceLease::acquire(&dir.to_string_lossy())?;
    fs::create_dir_all(&dir).map_err(|_| MlsError::protocol("send directory creation"))?;
    {
        let _device = DeviceLease::acquire(&c.root)?;
        check_device(&c)?;
    }
    if dir.join("job.age").exists() {
        return Ok(input.id);
    }
    let result = (|| {
        // Capture owns a temporary file. Copy and flush before accepting the job.
        let mut source =
            fs::File::open(&input.source).map_err(|_| MlsError::protocol("captured media read"))?;
        let mut options = fs::OpenOptions::new();
        options.write(true).create(true).truncate(true);
        #[cfg(unix)]
        {
            use std::os::unix::fs::OpenOptionsExt;
            options.mode(0o600);
        }
        let mut target = options
            .open(dir.join("source"))
            .map_err(|_| MlsError::protocol("queued media creation"))?;
        std::io::copy(&mut source, &mut target)
            .map_err(|_| MlsError::protocol("queued media copy"))?;
        target
            .flush()
            .and_then(|()| target.sync_all())
            .map_err(|_| MlsError::protocol("queued media flush"))?;
        let job = Job {
            created_at: now()?,
            failure: None,
            id: input.id,
            kind: input.kind,
            recipients: input.recipients,
            group_id: input.group_id,
            phase: Phase::Compress,
            undelivered: Vec::new(),
            legacy_ciphertext: false,
        };
        save(&c, &job)?;
        Ok(job.id)
    })();
    if result.is_err() && !dir.join("job.age").exists() {
        fs::remove_dir_all(&dir).map_err(|_| MlsError::protocol("incomplete send cleanup"))?;
    }
    result
}

/// One checkpoint per call permits OS expiration/cancellation between phases.
/// Compression completion uses a flushed, atomically renamed `compressed` file.
#[uniffi::export]
pub fn advance_send_job(config: String, id: String) -> Result<SendStep, MlsError> {
    let c = SendConfig::parse(&config)?;
    let dir = directory(&c, &id)?;
    let _job = DeviceLease::acquire(&dir.to_string_lossy())?;
    let mut job = read(&c, &id)?;
    let expired = now()?.saturating_sub(job.created_at) > 86_400_000;
    // Reauthorization also follows interrupted uploads, whose response may be
    // lost after delivery. Reconcile these before retrying or expiring locally.
    if expired
        && !matches!(
            job.phase,
            Phase::Authorize
                | Phase::Upload { .. }
                | Phase::Confirm
                | Phase::Sent
                | Phase::Failed { .. }
        )
    {
        job.phase = Phase::Failed {
            message: EXPIRED.into(),
            reason: SendReason::Expired,
        };
        job.failure = None;
        save(&c, &job)?;
    }
    if !expired
        && let Some(failure) = &job.failure
        && failure.disposition == SendDisposition::Blocked
    {
        return Ok(SendStep::Paused {
            failure: failure.clone(),
        });
    }
    if job.failure.take().is_some() {
        save(&c, &job)?;
    }
    match advance(&c, &mut job, expired) {
        Ok(step) => Ok(step),
        Err(error) => record_failure(&c, &mut job, SendFailure::from_error(error)),
    }
}

/// Conversations of one send published at once. Each conversation's state
/// file, MLS log and server operation are independent, so their round trips
/// overlap; every conversation still publishes in its own order.
const PARALLEL_PUBLISHES: usize = 4;

/// Runs `publish` for every conversation, `PARALLEL_PUBLISHES` at a time,
/// with the calling thread as one of the workers (a single conversation
/// spawns no thread). Like the former sequential loop, no further
/// conversation starts after a failure, and the first failure in conversation
/// order is returned. A retry finds already published conversations and skips
/// them. A conversation listed twice is refused before anything is published,
/// since its two publications would race on one state file.
fn publish_all(
    ids: &[String],
    publish: impl Fn(&str) -> Result<(), MlsError> + Sync,
) -> Result<(), MlsError> {
    use std::sync::{
        Mutex,
        atomic::{AtomicBool, AtomicUsize, Ordering},
    };
    let mut unique = std::collections::BTreeSet::new();
    if let Some(duplicate) = ids.iter().find(|id| !unique.insert(id.as_str())) {
        return Err(MlsError::Protocol {
            operation: "prepared conversation uniqueness".into(),
            recovery: format!(
                "The server listed conversation {duplicate} twice for this send. Nothing was published and the queued whisp is unchanged. Retry; if it persists, report it."
            ),
        });
    }
    let next = AtomicUsize::new(0);
    let failed = AtomicBool::new(false);
    let results: Mutex<Vec<Option<Result<(), MlsError>>>> =
        Mutex::new((0..ids.len()).map(|_| None).collect());
    let work = || {
        while !failed.load(Ordering::SeqCst) {
            let index = next.fetch_add(1, Ordering::SeqCst);
            let Some(id) = ids.get(index) else { break };
            let result = publish(id);
            if result.is_err() {
                failed.store(true, Ordering::SeqCst);
            }
            if let Ok(mut results) = results.lock()
                && let Some(slot) = results.get_mut(index)
            {
                *slot = Some(result);
            }
        }
    };
    std::thread::scope(|scope| {
        for _ in 1..PARALLEL_PUBLISHES.min(ids.len()) {
            scope.spawn(work);
        }
        work();
    });
    let results = results
        .into_inner()
        .map_err(|_| MlsError::protocol("parallel publication results"))?;
    for result in results.into_iter().flatten() {
        result?;
    }
    Ok(())
}

const EXPIRED: &str = "This queued whisp expired after 24 hours. Capture and send it again.";
const UNREACHABLE: &str = "Not sent. Ask your friends to update whisp, then send it again.";

fn record_failure(
    c: &SendConfig,
    job: &mut Job,
    failure: SendFailure,
) -> Result<SendStep, MlsError> {
    if failure.disposition == SendDisposition::Terminal {
        job.phase = Phase::Failed {
            message: failure.message.clone(),
            reason: failure.reason,
        };
        job.failure = None;
        save(c, job)?;
        cleanup(&directory(c, &job.id)?)?;
        Ok(SendStep::Failed {
            message: failure.message,
        })
    } else {
        job.failure = Some(failure.clone());
        save(c, job)?;
        Ok(SendStep::Paused { failure })
    }
}

fn advance(c: &SendConfig, job: &mut Job, expired: bool) -> Result<SendStep, MlsError> {
    let id = job.id.clone();
    let dir = directory(c, &id)?;
    match &job.phase {
        Phase::Sent => {
            cleanup(&dir)?;
            return Ok(SendStep::Sent);
        }
        Phase::Failed { message, .. } => {
            cleanup(&dir)?;
            return Ok(SendStep::Failed {
                message: message.clone(),
            });
        }
        _ => (),
    }
    let api = Api::new(c)?;
    match &job.phase {
        Phase::Compress if dir.join("compressed").is_file() => job.phase = Phase::Encrypt,
        Phase::Compress => {
            return Ok(SendStep::Compress {
                kind: job.kind,
                source: dir.join("source").to_string_lossy().into_owned(),
                output: dir.join("compressed").to_string_lossy().into_owned(),
            });
        }
        Phase::Encrypt => {
            // An interrupted encryption has no published descriptor, so discard it.
            remove(&dir.join("ciphertext.age"))?;
            remove(&dir.join("ciphertext.legacy.age"))?;
            let key = encrypt_attachment_pq_sync(
                dir.join("compressed").to_string_lossy().into_owned(),
                dir.join("ciphertext.age").to_string_lossy().into_owned(),
            )?;
            job.legacy_ciphertext = false;
            job.phase = Phase::Publish {
                descriptor: Descriptor {
                    version: 1,
                    message_id: id.clone(),
                    sender_id: c.user_id.clone(),
                    group_id: job.group_id.clone(),
                    key,
                    mime_type: match job.kind {
                        MediaKind::Photo => "image/jpeg",
                        MediaKind::Video => "video/mp4",
                    }
                    .into(),
                    thumbhash: None,
                },
                finalized: false,
            };
        }
        Phase::Publish {
            descriptor,
            finalized,
        } => {
            let mut descriptor = descriptor.clone();
            let mut already_finalized = *finalized;
            // The same OS lock guards foreground receives, provisioning and reset.
            let _device = DeviceLease::acquire(&c.root)?;
            let mut recovered = std::collections::HashSet::new();
            let waiting = loop {
                let (prepared, identity) = prepare(c, &api, job)?;
                let partial = prepared.supports_partial_delivery && job.group_id.is_none();
                let mut waiting = Vec::new();
                let mut sending = Vec::new();
                let mut receipts = std::collections::HashMap::new();
                for conversation in prepared.conversations {
                    if partial && !conversation.ready {
                        waiting.extend(conversation.recipient_id);
                    } else {
                        if let (Some(delivery), Some(recipient)) =
                            (conversation.receipt_id, conversation.recipient_id)
                        {
                            if job.group_id.is_some()
                                || !job.recipients.contains(&recipient)
                                || uuid::Uuid::parse_str(&delivery).is_err()
                            {
                                return Err(MlsError::protocol("receipt audience"));
                            }
                            receipts.insert(conversation.id.clone(), (delivery, recipient));
                        }
                        sending.push(conversation.id);
                    }
                }
                let sealed = sending.len();
                if sealed == 0 {
                    // Nobody can receive it, so there is nothing to upload.
                    job.undelivered = waiting;
                    job.phase = Phase::Failed {
                        message: UNREACHABLE.into(),
                        reason: SendReason::RecipientUpdateRequired,
                    };
                    save(c, job)?;
                    cleanup(&dir)?;
                    return Ok(SendStep::Failed {
                        message: UNREACHABLE.into(),
                    });
                }
                if !already_finalized {
                    // Use post-quantum attachment encryption whenever every ready
                    // conversation in this send uses CNSA 2.0 (0x0906, guaranteed
                    // to support age::pq decryption). If any recipient is on an
                    // older build (or an older server omits `encryption`), stream
                    // a legacy X25519 copy directly in memory so they can still
                    // open the whisp without ever writing plaintext to disk.
                    let all_cnsa = sending.iter().all(|conv_id| {
                        prepared.encryption.iter().any(|entry| {
                            entry.conversation_id == *conv_id
                                && entry.ciphersuite == MlsCiphersuite::Cnsa.codepoint()
                        })
                    });
                    if !all_cnsa && crate::attachment::is_pq_key(&descriptor.key) {
                        let legacy_path = dir.join("ciphertext.legacy.age");
                        remove(&legacy_path)?;
                        let legacy_key = crate::attachment::reencrypt_attachment_legacy_sync(
                            dir.join("ciphertext.age").to_string_lossy().into_owned(),
                            &descriptor.key,
                            legacy_path.to_string_lossy().into_owned(),
                        )?;
                        descriptor.key = legacy_key;
                        job.legacy_ciphertext = true;
                    }
                    job.phase = Phase::Publish {
                        descriptor: descriptor.clone(),
                        finalized: true,
                    };
                    save(c, job)?;
                    already_finalized = true;
                }
                match publish_all(&sending, |id| {
                    let copies = match receipts.get(id) {
                        Some((delivery, recipient)) => history::Receipt {
                            delivery,
                            recipient,
                            sender: &c.user_id,
                        }
                        .copies(
                            &c.root,
                            &identity,
                            &c.device_id,
                            matches!(job.kind, MediaKind::Video),
                            &prepared.receipt_targets,
                        )?,
                        None => Vec::new(),
                    };
                    conversation::send(
                        &api,
                        id,
                        &descriptor,
                        prepared.supports_atomic_begin,
                        prepared.supports_application_publish,
                        &copies,
                    )
                }) {
                    Ok(()) => break waiting,
                    Err(MlsError::ConversationStateLost {
                        conversation_id,
                        reason,
                    }) => {
                        if recovered.insert(conversation_id.clone())
                            && conversation::recover_conversation(&api, &conversation_id)?
                        {
                            continue;
                        }
                        return Err(MlsError::ConversationStateLost {
                            conversation_id,
                            reason,
                        });
                    }
                    Err(error) => return Err(error),
                }
            };
            job.undelivered = waiting;
            // Kept until no recipient has it unread, for their newer devices.
            crate::held::hold(c, &descriptor)?;
            job.phase = Phase::AuthorizeFresh;
        }
        Phase::AuthorizeFresh => {
            let size = fs::metadata(upload_ciphertext(&dir, job))
                .map_err(|_| MlsError::protocol("ciphertext metadata read"))?
                .len();
            job.phase = Phase::Upload {
                url: api.presign(&id, size)?,
            };
        }
        Phase::Authorize | Phase::Upload { .. } | Phase::Confirm => {
            #[derive(Deserialize)]
            #[serde(tag = "status", rename_all = "lowercase")]
            enum DeliveryStatus {
                Sent,
                Pending,
                Failed { message: String },
            }
            let status: DeliveryStatus = api.call("uploadStatus", false, json!({"draftId":id}))?;
            match status {
                DeliveryStatus::Sent => job.phase = Phase::Sent,
                DeliveryStatus::Failed { message } => {
                    job.phase = Phase::Failed {
                        message,
                        reason: SendReason::Unknown,
                    }
                }
                DeliveryStatus::Pending if expired => {
                    return record_failure(
                        c,
                        job,
                        SendFailure {
                            disposition: SendDisposition::Terminal,
                            message: "This queued upload expired. Capture and send it again."
                                .into(),
                            reason: SendReason::Expired,
                        },
                    );
                }
                DeliveryStatus::Pending if matches!(job.phase, Phase::Authorize) => {
                    let size = fs::metadata(upload_ciphertext(&dir, job))
                        .map_err(|_| MlsError::protocol("ciphertext metadata read"))?
                        .len();
                    job.phase = Phase::Upload {
                        url: api.presign(&id, size)?,
                    };
                }
                DeliveryStatus::Pending => {
                    return Ok(match &job.phase {
                        Phase::Upload { url } => SendStep::Upload {
                            transfer: SendUpload {
                                url: url.clone(),
                                file: upload_ciphertext(&dir, job).to_string_lossy().into_owned(),
                                id,
                            },
                        },
                        _ => SendStep::Confirm,
                    });
                }
            }
        }
        Phase::Sent | Phase::Failed { .. } => {
            unreachable!("terminal phases handled before network setup")
        }
    }
    save(c, job)?;
    // Erase plaintext as soon as the encrypted checkpoint is durable.
    if !matches!(job.phase, Phase::Compress | Phase::Encrypt) {
        remove(&dir.join("source"))?;
        remove(&dir.join("compressed"))?;
        remove(&dir.join("compressed.partial"))?;
    }
    // Return a newly authorized transfer immediately, after making it durable.
    // It does not need another uploadStatus round trip. A
    // restarted worker still enters Phase::Upload above and rechecks delivery.
    if let Phase::Upload { url } = &job.phase {
        return Ok(SendStep::Upload {
            transfer: SendUpload {
                url: url.clone(),
                file: upload_ciphertext(&dir, job).to_string_lossy().into_owned(),
                id,
            },
        });
    }
    Ok(SendStep::Continue)
}
#[uniffi::export]
pub fn complete_send_upload(config: String, id: String, success: bool) -> Result<(), MlsError> {
    let c = SendConfig::parse(&config)?;
    let dir = directory(&c, &id)?;
    let _job = DeviceLease::acquire(&dir.to_string_lossy())?;
    let mut job = read(&c, &id)?;
    if matches!(job.phase, Phase::Upload { .. }) {
        job.phase = if success {
            Phase::Confirm
        } else {
            Phase::Authorize
        };
        save(&c, &job)?;
    }
    Ok(())
}
#[uniffi::export]
pub fn send_job_statuses(config: String) -> Result<Vec<SendJobStatus>, MlsError> {
    let c = SendConfig::parse(&config)?;
    let root = Path::new(&c.root).join("sends");
    if !root.exists() {
        return Ok(Vec::new());
    }
    let mut jobs = Vec::new();
    for entry in fs::read_dir(root).map_err(|_| MlsError::protocol("send queue read"))? {
        let entry = entry.map_err(|_| MlsError::protocol("send queue entry read"))?;
        let id = entry.file_name().to_string_lossy().into_owned();
        if uuid::Uuid::parse_str(&id).is_err() {
            continue;
        }
        if !entry.path().join("job.age").exists() {
            // Enqueue owns this same lock from before directory creation until
            // the journal is durable. Never delete a copy still in progress.
            if let Some(_lease) = DeviceLease::try_acquire(&entry.path().to_string_lossy())?
                && entry.path().exists()
                && !entry.path().join("job.age").exists()
            {
                fs::remove_dir_all(entry.path())
                    .map_err(|_| MlsError::protocol("orphan send cleanup"))?;
            }
            continue;
        }
        let job = read(&c, &id)?;
        let delivered = if matches!(job.phase, Phase::Sent) {
            job.recipients
                .iter()
                .filter(|r| !job.undelivered.contains(r))
                .cloned()
                .collect()
        } else {
            Vec::new()
        };
        let (status, error, reason) = match job.phase {
            Phase::Sent => (SendStatus::Sent, None, None),
            Phase::Failed { message, reason } => (SendStatus::Failed, Some(message), Some(reason)),
            _ => match job.failure {
                Some(failure) => (
                    if failure.disposition == SendDisposition::Blocked {
                        SendStatus::Blocked
                    } else {
                        SendStatus::Uploading
                    },
                    Some(failure.message),
                    Some(failure.reason),
                ),
                None => (SendStatus::Uploading, None, None),
            },
        };
        jobs.push(SendJobStatus {
            id,
            delivered,
            kind: job.kind,
            recipients: job.recipients,
            group_id: job.group_id,
            status,
            error,
            reason,
            created_at: job.created_at,
        });
    }
    jobs.sort_by_key(|job| job.created_at);
    Ok(jobs)
}

/// JSON is the Expo boundary only; native workers use generated records.
#[uniffi::export]
pub fn list_send_jobs(config: String) -> Result<String, MlsError> {
    serde_json::to_string(&send_job_statuses(config)?)
        .map_err(|_| MlsError::protocol("send status encoding"))
}

#[uniffi::export]
pub fn pause_send_job(
    config: String,
    id: String,
    reason: SendInterruption,
) -> Result<SendStep, MlsError> {
    let c = SendConfig::parse(&config)?;
    let dir = directory(&c, &id)?;
    let _job = DeviceLease::acquire(&dir.to_string_lossy())?;
    let mut job = read(&c, &id)?;
    record_failure(&c, &mut job, reason.into())
}

/// Explicit foreground recovery releases jobs that required user action.
#[uniffi::export]
pub fn retry_send_job(config: String, id: String) -> Result<(), MlsError> {
    let c = SendConfig::parse(&config)?;
    let dir = directory(&c, &id)?;
    let _job = DeviceLease::acquire(&dir.to_string_lossy())?;
    if !dir.join("job.age").exists() {
        return Ok(());
    }
    let mut job = read(&c, &id)?;
    job.failure = None;
    save(&c, &job)
}
#[uniffi::export]
pub fn acknowledge_send_job(config: String, id: String) -> Result<(), MlsError> {
    let c = SendConfig::parse(&config)?;
    let dir = directory(&c, &id)?;
    let _job = DeviceLease::acquire(&dir.to_string_lossy())?;
    if !dir.join("job.age").exists() {
        return Ok(());
    }
    let job = read(&c, &id)?;
    if matches!(job.phase, Phase::Sent | Phase::Failed { .. }) {
        cleanup(&dir)?;
        fs::remove_dir_all(dir).map_err(|_| MlsError::protocol("completed send cleanup"))?;
    }
    Ok(())
}

fn now() -> Result<u64, MlsError> {
    let millis = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map_err(|_| MlsError::protocol("send clock validation"))?
        .as_millis();
    u64::try_from(millis).map_err(|_| MlsError::protocol("send clock overflow"))
}

#[cfg(test)]
mod publish_all_tests {
    use super::*;
    use std::{
        sync::{
            Condvar, Mutex,
            atomic::{AtomicUsize, Ordering},
        },
        time::Duration,
    };

    fn ids(count: usize) -> Vec<String> {
        (0..count).map(|i| format!("conversation-{i}")).collect()
    }

    #[test]
    fn publishes_every_conversation_once_with_bounded_overlap() {
        let conversations = ids(10);
        let active = Mutex::new(0usize);
        let changed = Condvar::new();
        let calls = AtomicUsize::new(0);
        let peak = AtomicUsize::new(0);
        let published = Mutex::new(Vec::new());
        publish_all(&conversations, |id| {
            let mut now = active.lock().unwrap();
            *now += 1;
            peak.fetch_max(*now, Ordering::SeqCst);
            changed.notify_all();
            // The first wave proceeds only once all of it is in flight, which
            // a sequential loop never reaches. The timeout only keeps such a
            // regression from hanging the suite.
            if calls.fetch_add(1, Ordering::SeqCst) < PARALLEL_PUBLISHES {
                now = changed
                    .wait_timeout_while(now, Duration::from_secs(10), |active| {
                        *active < PARALLEL_PUBLISHES
                    })
                    .unwrap()
                    .0;
            }
            drop(now);
            // Stands in for the sync, begin and append round trips.
            std::thread::sleep(Duration::from_millis(40));
            published.lock().unwrap().push(id.to_owned());
            *active.lock().unwrap() -= 1;
            Ok(())
        })
        .unwrap();
        let mut published = published.into_inner().unwrap();
        published.sort();
        let mut expected = conversations.clone();
        expected.sort();
        assert_eq!(published, expected);
        assert_eq!(peak.load(Ordering::SeqCst), PARALLEL_PUBLISHES);
    }

    #[test]
    fn a_single_conversation_publishes_on_the_calling_thread() {
        let caller = std::thread::current().id();
        let mut threads = Mutex::new(Vec::new());
        publish_all(&ids(1), |_| {
            threads.lock().unwrap().push(std::thread::current().id());
            Ok(())
        })
        .unwrap();
        assert_eq!(*threads.get_mut().unwrap(), vec![caller]);
    }

    #[test]
    fn a_conversation_listed_twice_is_refused_before_any_publication() {
        let mut conversations = ids(3);
        conversations.push(conversations[1].clone());
        let attempted = AtomicUsize::new(0);
        let error = publish_all(&conversations, |_| {
            attempted.fetch_add(1, Ordering::SeqCst);
            Ok(())
        })
        .unwrap_err();
        assert!(
            error.to_string().contains("conversation-1 twice"),
            "{error}"
        );
        assert_eq!(attempted.load(Ordering::SeqCst), 0);
    }

    #[test]
    fn stops_starting_conversations_after_a_failure_and_reports_the_first_in_order() {
        let conversations = ids(12);
        let attempted = AtomicUsize::new(0);
        let error = publish_all(&conversations, |id| {
            attempted.fetch_add(1, Ordering::SeqCst);
            std::thread::sleep(Duration::from_millis(5));
            match id {
                "conversation-1" => Err(MlsError::protocol("first")),
                "conversation-2" => Err(MlsError::protocol("second")),
                _ => Ok(()),
            }
        })
        .unwrap_err();
        assert_eq!(error.to_string(), MlsError::protocol("first").to_string());
        assert!(attempted.load(Ordering::SeqCst) < conversations.len());
        assert!(publish_all(&[], |_| Err(MlsError::protocol("never"))).is_ok());
    }
}
