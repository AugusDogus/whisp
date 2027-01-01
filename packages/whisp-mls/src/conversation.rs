//! Native sender uses the same versioned, encrypted records as foreground receives.
//! All entry points require the caller's cross-process device lease.
use crate::device_lock::DeviceLease;
use crate::send_api::{Api, SendConfig};
use crate::{
    MlsCiphersuite, MlsClient, MlsError, ReceivedMessage, decode_base64, encode_base64, open_local,
    seal_local, write_private_file,
};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use std::{
    collections::{BTreeMap, HashSet},
    fs,
};

#[path = "conversation_application.rs"]
mod application;
#[path = "conversation_suite.rs"]
mod suite;

#[derive(Clone, Deserialize, Serialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub(crate) struct Member {
    pub(crate) device_id: String,
    pub(crate) user_id: String,
    pub(crate) signature_key: String,
}
#[derive(Clone, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct Descriptor {
    pub version: u8,
    pub message_id: String,
    pub sender_id: String,
    pub group_id: Option<String>,
    pub key: String,
    pub mime_type: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub thumbhash: Option<String>,
}
impl Descriptor {
    fn valid(&self) -> bool {
        self.version == 1
            && uuid::Uuid::parse_str(&self.message_id).is_ok()
            && !self.sender_id.is_empty()
            && !self.key.is_empty()
            && self.key.len() <= 256
            && matches!(self.mime_type.as_str(), "image/jpeg" | "video/mp4")
            && self.thumbhash.as_ref().is_none_or(|s| s.len() <= 256)
    }
}
#[derive(Clone, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
struct State {
    snapshot: String,
    cursor: u64,
    members: Vec<Member>,
    descriptors: BTreeMap<String, Descriptor>,
    #[serde(default)]
    welcome_key_package_id: Option<String>,
    #[serde(default)]
    last_key_update: Option<u64>,
    #[serde(default)]
    sent_since_key_update: u32,
    // Only accepted own messages beyond the contiguous event cursor. OpenMLS
    // cannot decrypt its own applications, so sync must match these exact bytes.
    #[serde(default)]
    outgoing: BTreeMap<u64, application::SentApplication>,
}
#[derive(Deserialize, Serialize)]
#[serde(untagged)]
enum Pending {
    // Keep the legacy journal representation readable across native upgrades.
    Commit {
        #[serde(rename = "operationId")]
        operation_id: String,
        next: State,
    },
    Application {
        application: application::PendingApplication,
    },
}
const CONVERSATION_RECORD_VERSION: u32 = 1;

fn default_record_version() -> u32 {
    CONVERSATION_RECORD_VERSION
}

#[derive(Default, Deserialize, Serialize)]
struct Record {
    current: Option<State>,
    pending: Option<Pending>,
}
#[derive(Serialize)]
struct SavedRecord<'a> {
    version: u32,
    current: &'a Option<State>,
    pending: &'a Option<Pending>,
}
#[derive(Deserialize)]
struct LoadedRecord {
    #[serde(default = "default_record_version")]
    version: u32,
    current: Option<State>,
    pending: Option<Pending>,
}
#[derive(Deserialize)]
struct Revision {
    revision: Option<u64>,
}
fn path(c: &SendConfig, id: &str) -> Result<String, MlsError> {
    uuid::Uuid::parse_str(id).map_err(|_| MlsError::protocol("conversation ID validation"))?;
    Ok(format!(
        "{}/conversations/{id}.age",
        c.root.trim_end_matches('/')
    ))
}
fn restore(c: &SendConfig, snapshot: &str) -> Result<MlsClient, MlsError> {
    MlsClient::restore_state(decode_base64(snapshot.into())?, c.storage_key.clone())
}
fn identity_readable(c: &SendConfig) -> bool {
    let identity_path = format!("{}/identity.age", c.root.trim_end_matches('/'));
    let Ok(encoded) = fs::read_to_string(identity_path) else {
        return false;
    };
    restore(c, &encoded).is_ok()
}
pub(super) fn restore_conversation(
    c: &SendConfig,
    id: &str,
    snapshot: &str,
) -> Result<MlsClient, MlsError> {
    match restore(c, snapshot) {
        Ok(client) => Ok(client),
        Err(error) => {
            if identity_readable(c) {
                Err(MlsError::conversation_state_lost(
                    id,
                    "conversation snapshot could not be restored",
                ))
            } else {
                Err(error)
            }
        }
    }
}
fn read(path: &str) -> Result<String, MlsError> {
    fs::read_to_string(path).map_err(|_| MlsError::protocol("conversation state read"))
}
fn save(c: &SendConfig, id: &str, record: &Record) -> Result<(), MlsError> {
    let envelope = SavedRecord {
        version: CONVERSATION_RECORD_VERSION,
        current: &record.current,
        pending: &record.pending,
    };
    let json = serde_json::to_string(&envelope)
        .map_err(|_| MlsError::protocol("conversation state encoding"))?;
    write_private_file(
        path(c, id)?,
        encode_base64(seal_local(json, c.storage_key.clone())?),
    )
}
pub(crate) fn pin(
    root: &str,
    roster: &[Member],
    ciphersuite: MlsCiphersuite,
) -> Result<(), MlsError> {
    // Conversations publish in parallel and share pins (the sender's own other
    // devices are in every conversation). Check-then-write stays atomic, so a
    // conflicting key can never be pinned by a concurrent conversation.
    static PINS: std::sync::Mutex<()> = std::sync::Mutex::new(());
    let _pins = PINS
        .lock()
        .map_err(|_| MlsError::protocol("device identity pin lock"))?;
    #[derive(Serialize, Deserialize, PartialEq)]
    #[serde(rename_all = "camelCase")]
    struct Pin {
        user_id: String,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        signature_key: Option<String>,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        pq_signature_key: Option<String>,
    }
    let is_cnsa = ciphersuite == MlsCiphersuite::Cnsa;
    for member in roster {
        uuid::Uuid::parse_str(&member.device_id)
            .map_err(|_| MlsError::protocol("member device ID validation"))?;
        let path = format!(
            "{}/peer-{}.json",
            root.trim_end_matches('/'),
            member.device_id
        );
        if std::path::Path::new(&path).exists() {
            let mut actual: Pin = serde_json::from_str(&read(&path)?)
                .map_err(|_| MlsError::protocol("device identity pin decoding"))?;
            if actual.user_id != member.user_id {
                return Err(MlsError::protocol("device identity pin verification"));
            }
            let slot = if is_cnsa {
                &mut actual.pq_signature_key
            } else {
                &mut actual.signature_key
            };
            match slot {
                Some(pinned) if pinned == &member.signature_key => (),
                Some(_) => return Err(MlsError::protocol("device identity pin verification")),
                None => {
                    *slot = Some(member.signature_key.clone());
                    write_private_file(
                        path,
                        serde_json::to_string(&actual)
                            .map_err(|_| MlsError::protocol("device identity pin encoding"))?,
                    )?;
                }
            }
        } else {
            let expected = Pin {
                user_id: member.user_id.clone(),
                signature_key: (!is_cnsa).then(|| member.signature_key.clone()),
                pq_signature_key: is_cnsa.then(|| member.signature_key.clone()),
            };
            write_private_file(
                path,
                serde_json::to_string(&expected)
                    .map_err(|_| MlsError::protocol("device identity pin encoding"))?,
            )?;
        }
    }
    Ok(())
}
fn verify(client: &MlsClient, id: &str, roster: &[Member]) -> Result<(), MlsError> {
    let actual = client.members()?;
    let distinct: std::collections::HashSet<_> = actual.iter().map(|m| &m.device_id).collect();
    if client.group_id()? != id.as_bytes()
        || actual.len() != roster.len()
        || distinct.len() != actual.len()
        || actual.iter().any(|m| {
            !roster.iter().any(|r| {
                r.device_id == m.device_id
                    && r.signature_key == encode_base64(m.signature_key.clone())
            })
        })
    {
        return Err(MlsError::protocol("authorized MLS membership verification"));
    }
    Ok(())
}
fn retire(api: &Api, id: &str, current: &mut State) -> Result<(), MlsError> {
    if let Some(key) = &current.welcome_key_package_id {
        uuid::Uuid::parse_str(key).map_err(|_| MlsError::protocol("Welcome key ID validation"))?;
        let path = format!(
            "{}/packages/{key}.age",
            api.config.root.trim_end_matches('/')
        );
        match fs::remove_file(path) {
            Ok(()) => (),
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => (),
            Err(_) => return Err(MlsError::protocol("Welcome private key retirement")),
        }
        api.call::<Value>(
            "acknowledgeWelcome",
            true,
            json!({"deviceId":api.config.device_id,"keyPackageId":key}),
        )?;
        current.welcome_key_package_id = None;
        save(
            api.config,
            id,
            &Record {
                current: Some(current.clone()),
                pending: None,
            },
        )?;
    }
    Ok(())
}
fn recover(api: &Api, id: &str) -> Result<(Option<State>, Option<application::Outcome>), MlsError> {
    let Some(mut record) = load(api.config, id)? else {
        return Ok((None, None));
    };
    let mut outcome = None;
    if let Some(pending) = record.pending.take() {
        match pending {
            Pending::Commit { operation_id, next } => {
                let result: Revision = api.call(
                    "settle",
                    true,
                    json!({"deviceId":api.config.device_id,"operationId":operation_id}),
                )?;
                if let Some(revision) = result.revision {
                    if revision != next.cursor {
                        return Err(MlsError::protocol("pending MLS revision verification"));
                    }
                    record.current = Some(next);
                }
                save(api.config, id, &record)?;
            }
            Pending::Application { application } => {
                let current = record.current.ok_or_else(|| {
                    MlsError::protocol("missing advanced application ratchet state")
                })?;
                let (current, result) = application::publish(api, id, current, application)?;
                record.current = Some(current);
                outcome = Some(result);
            }
        }
    }
    if let Some(current) = &mut record.current {
        retire(api, id, current)?;
    }
    Ok((record.current, outcome))
}

fn load(c: &SendConfig, id: &str) -> Result<Option<Record>, MlsError> {
    let encoded = match fs::read_to_string(path(c, id)?) {
        Ok(encoded) => encoded,
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => return Ok(None),
        Err(_) => {
            return Err(if identity_readable(c) {
                MlsError::conversation_state_lost(id, "conversation state could not be read")
            } else {
                MlsError::protocol("conversation state read")
            });
        }
    };
    let decoded = decode_base64(encoded)
        .and_then(|bytes| open_local(bytes, c.storage_key.clone()))
        .and_then(|text| {
            serde_json::from_str::<LoadedRecord>(&text)
                .map_err(|_| MlsError::protocol("conversation state decoding"))
        });
    match decoded {
        Ok(loaded) => {
            if loaded.version != CONVERSATION_RECORD_VERSION {
                return Err(MlsError::protocol(
                    "unsupported conversation journal version",
                ));
            }
            Ok(Some(Record {
                current: loaded.current,
                pending: loaded.pending,
            }))
        }
        Err(_) => Err(if identity_readable(c) {
            MlsError::conversation_state_lost(id, "conversation state could not be decoded")
        } else {
            MlsError::protocol("conversation state decoding")
        }),
    }
}

/// Replaces one lost or unreadable conversation on the server and deletes only
/// its local state file, keeping device identity, other conversations, and
/// queued sends intact. Returns `true` when the server retired the broken
/// session and created a replacement.
pub(crate) fn recover_conversation(api: &Api, id: &str) -> Result<bool, MlsError> {
    let file = path(api.config, id)?;
    if !identity_readable(api.config) {
        return Err(MlsError::protocol("device identity verification"));
    }
    #[derive(Deserialize)]
    struct Replaced {
        replaced: bool,
    }
    let replaced = match api.call::<Replaced>(
        "replaceConversation",
        true,
        json!({"deviceId": api.config.device_id, "conversationId": id}),
    ) {
        Ok(result) => result.replaced,
        // Older backends without targeted replacement keep the original error path.
        Err(MlsError::Request { status: 404, .. }) => return Ok(false),
        Err(error) => return Err(error),
    };
    match fs::remove_file(file) {
        Ok(()) => (),
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => (),
        Err(_) => return Err(MlsError::protocol("corrupt conversation state removal")),
    }
    Ok(replaced)
}

fn cached_descriptor(
    c: &SendConfig,
    id: &str,
    message_id: &str,
) -> Result<Option<String>, MlsError> {
    uuid::Uuid::parse_str(message_id).map_err(|_| MlsError::protocol("message ID validation"))?;
    let Some(current) = usable_state(c, id)? else {
        return Ok(None);
    };
    descriptor_text(&current, message_id)
}

/// The conversation's current state when it may serve cached descriptors.
fn usable_state(c: &SendConfig, id: &str) -> Result<Option<State>, MlsError> {
    let Some(record) = load(c, id)? else {
        return Ok(None);
    };
    // A send interrupted after append or a Welcome awaiting acknowledgement must
    // finish crash recovery before its current state can be used as a shortcut.
    if record.pending.is_some() {
        return Ok(None);
    }
    let Some(current) = record.current else {
        return Ok(None);
    };
    if current.welcome_key_package_id.is_some() {
        return Ok(None);
    }
    if !current
        .members
        .iter()
        .any(|member| member.device_id == c.device_id && member.user_id == c.user_id)
    {
        return Err(MlsError::protocol(
            "cached descriptor device membership verification",
        ));
    }
    Ok(Some(current))
}

fn descriptor_text(current: &State, message_id: &str) -> Result<Option<String>, MlsError> {
    current
        .descriptors
        .get(message_id)
        .map(|descriptor| {
            if !descriptor.valid() || descriptor.message_id != message_id {
                return Err(MlsError::protocol("cached descriptor validation"));
            }
            serde_json::to_string(descriptor)
                .map_err(|_| MlsError::protocol("cached descriptor encoding"))
        })
        .transpose()
}

/// `cached_descriptor` for several whisps of one conversation, decrypting its
/// state once. An invalid message ID or descriptor yields `None` for that
/// whisp only; state that cannot be read or verified fails the whole call.
fn cached_descriptors(
    c: &SendConfig,
    id: &str,
    message_ids: &[String],
) -> Result<Vec<Option<String>>, MlsError> {
    let current = usable_state(c, id)?;
    Ok(message_ids
        .iter()
        .map(|message_id| {
            uuid::Uuid::parse_str(message_id).ok()?;
            descriptor_text(current.as_ref()?, message_id)
                .ok()
                .flatten()
        })
        .collect())
}
#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Welcome {
    key_package_id: String,
    /// Set when the Welcome claims a last-resort key, whose private state is
    /// stored under the reusable key's ID and kept for later Welcomes.
    #[serde(default)]
    private_key_id: Option<String>,
    sequence: u64,
    members: Vec<Member>,
    data: String,
}
#[derive(Deserialize)]
#[serde(tag = "kind", rename_all = "camelCase")]
enum Entry {
    Commit {
        data: String,
        members: Vec<Member>,
    },
    #[serde(rename_all = "camelCase")]
    Application {
        data: String,
        sender_device_id: String,
        sender_id: String,
        message_id: String,
        group_id: Option<String>,
    },
}
#[derive(Deserialize)]
struct Event {
    sequence: u64,
    entry: Entry,
}
#[derive(Deserialize)]
struct ConversationRevision {
    revision: u64,
    #[serde(default)]
    ciphersuite: Option<u16>,
}
#[derive(Deserialize)]
struct Sync {
    conversation: ConversationRevision,
    welcome: Option<Welcome>,
    events: Vec<Event>,
    #[serde(default, rename = "historyPruned")]
    history_pruned: bool,
    #[serde(default, rename = "retainedMessageIds")]
    retained_message_ids: Option<Vec<String>>,
    #[serde(default, rename = "descriptorPublished")]
    descriptor_published: Option<bool>,
}
fn sync(
    api: &Api,
    id: &str,
    draft_id: Option<&str>,
) -> Result<(Option<State>, Option<bool>), MlsError> {
    let c = api.config;
    let (mut state, _) = recover(api, id)?;
    loop {
        let mut input = json!({"deviceId":c.device_id,"conversationId":id,"after":state.as_ref().map_or(0, |s| s.cursor)});
        if let Some(draft) = draft_id {
            input["draftId"] = json!(draft);
        }
        let result: Sync = api.call("sync", false, input)?;
        if state
            .as_ref()
            .is_some_and(|s| result.conversation.revision < s.cursor)
        {
            return Err(MlsError::protocol("MLS history rollback detection"));
        }
        if state.is_none() && result.conversation.revision == 0 {
            return Ok((None, result.descriptor_published));
        }
        if let Some(welcome) = result.welcome {
            uuid::Uuid::parse_str(&welcome.key_package_id)
                .map_err(|_| MlsError::protocol("Welcome ID validation"))?;
            let private_key = welcome
                .private_key_id
                .as_deref()
                .unwrap_or(&welcome.key_package_id);
            uuid::Uuid::parse_str(private_key)
                .map_err(|_| MlsError::protocol("Welcome private key ID validation"))?;
            // Retirement removes only `packages/{key_package_id}.age`, which
            // never exists for a last-resort claim, so the reusable key stays.
            let client = restore(
                c,
                &read(&format!(
                    "{}/packages/{private_key}.age",
                    c.root.trim_end_matches('/'),
                ))?,
            )?;
            client.join_group(decode_base64(welcome.data)?)?;
            let joined = client.ciphersuite()?;
            if joined != suite::parse(result.conversation.ciphersuite)? {
                return Err(suite::mismatch());
            }
            pin(&c.root, &welcome.members, joined)?;
            verify(&client, id, &welcome.members)?;
            if joined.is_post_quantum() {
                suite::record(c, joined, &welcome.members)?;
            }
            let mut current = State {
                snapshot: encode_base64(client.export_state(c.storage_key.clone())?),
                cursor: welcome.sequence,
                members: welcome.members,
                descriptors: state.map_or_else(BTreeMap::new, |s| s.descriptors),
                welcome_key_package_id: Some(welcome.key_package_id),
                last_key_update: None,
                sent_since_key_update: 0,
                outgoing: BTreeMap::new(),
            };
            save(
                c,
                id,
                &Record {
                    current: Some(current.clone()),
                    pending: None,
                },
            )?;
            retire(api, id, &mut current)?;
            state = Some(current);
        }
        let mut current = state.ok_or_else(|| {
            if identity_readable(c) {
                MlsError::conversation_state_lost(id, "private conversation state is missing")
            } else {
                MlsError::protocol("missing private conversation state")
            }
        })?;
        if result.history_pruned {
            return Err(if identity_readable(c) {
                MlsError::conversation_state_lost(
                    id,
                    "MLS event history expired after 90 days offline",
                )
            } else {
                MlsError::protocol("MLS event history expired")
            });
        }
        let empty = result.events.is_empty();
        if !empty {
            let client = restore_conversation(c, id, &current.snapshot)?;
            for event in result.events {
                if event.sequence != current.cursor + 1 {
                    return Err(MlsError::protocol("MLS event sequence verification"));
                }
                match event.entry {
                    Entry::Commit { data, members } => {
                        if !matches!(
                            client.process(decode_base64(data)?)?,
                            ReceivedMessage::GroupUpdated { .. }
                        ) {
                            return Err(MlsError::protocol("active MLS commit verification"));
                        }
                        pin(&c.root, &members, client.ciphersuite()?)?;
                        verify(&client, id, &members)?;
                        current.members = members;
                    }
                    Entry::Application {
                        data,
                        sender_device_id,
                        sender_id,
                        message_id,
                        group_id,
                    } => {
                        if sender_device_id == c.device_id {
                            if sender_id != c.user_id {
                                return Err(MlsError::protocol("own MLS sender authentication"));
                            }
                            let sent =
                                current.outgoing.remove(&event.sequence).ok_or_else(|| {
                                    MlsError::protocol("missing durable own application receipt")
                                })?;
                            sent.verify(&client, &data, &message_id, &group_id)?;
                            current.cursor = event.sequence;
                            continue;
                        }
                        // Application events cannot change membership. Reject
                        // invalid bytes/identity and advance past that event so
                        // one member cannot poison the immutable delivery log.
                        // Commit validation above remains fail-closed.
                        if !current
                            .members
                            .iter()
                            .any(|m| m.device_id == sender_device_id && m.user_id == sender_id)
                        {
                            current.cursor = event.sequence;
                            continue;
                        }
                        let plaintext = match decode_base64(data) {
                            Ok(bytes) => client.process_application(bytes, &sender_device_id)?,
                            Err(_) => None,
                        };
                        let Some(plaintext) = plaintext else {
                            current.cursor = event.sequence;
                            continue;
                        };
                        if let Ok(d) = serde_json::from_slice::<Descriptor>(&plaintext)
                            && d.valid()
                            && d.sender_id == sender_id
                            && d.message_id == message_id
                            && d.group_id == group_id
                        {
                            current.descriptors.insert(message_id, d);
                        }
                    }
                }
                current.cursor = event.sequence;
            }
            current.snapshot = encode_base64(client.export_state(c.storage_key.clone())?);
            save(
                c,
                id,
                &Record {
                    current: Some(current.clone()),
                    pending: None,
                },
            )?;
        }
        if current.cursor >= result.conversation.revision {
            let retained = match result.retained_message_ids {
                Some(retained) => retained,
                // Older backends return retention in a separate endpoint.
                None => api.call::<Vec<String>>(
                    "retainedMessages",
                    false,
                    json!({"deviceId":c.device_id,"conversationId":id}),
                )?,
            };
            retain_descriptors(c, id, &mut current, retained)?;
            return Ok((Some(current), result.descriptor_published));
        }
        if empty {
            return Err(MlsError::protocol("incomplete MLS event log"));
        }
        state = Some(current);
    }
}
fn retain_descriptors(
    c: &SendConfig,
    id: &str,
    current: &mut State,
    retained: Vec<String>,
) -> Result<(), MlsError> {
    let retained: HashSet<_> = retained.into_iter().collect();
    let previous_count = current.descriptors.len();
    current.descriptors.retain(|key, _| retained.contains(key));
    if current.descriptors.len() != previous_count {
        save(
            c,
            id,
            &Record {
                current: Some(current.clone()),
                pending: None,
            },
        )?;
    }
    Ok(())
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Package {
    device_id: String,
    user_id: String,
    signature_key: String,
    key_package_id: String,
    data: String,
}
#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Operation {
    operation_id: String,
    members: Vec<Member>,
    packages: Vec<Package>,
    /// MLS codepoint of the conversation; absent from pre-PQ servers.
    #[serde(default)]
    ciphersuite: Option<u16>,
}

#[derive(Deserialize)]
#[serde(tag = "kind", rename_all = "camelCase")]
enum BeginSend {
    #[serde(rename_all = "camelCase")]
    Published { retained_message_ids: Vec<String> },
    #[serde(rename_all = "camelCase")]
    Operation {
        operation: Operation,
        retained_message_ids: Vec<String>,
    },
}

fn begin_send(
    api: &Api,
    id: &str,
    draft_id: &str,
    current: &Option<State>,
    reshare: bool,
) -> Result<BeginSend, MlsError> {
    let mut input = json!({
        "deviceId":api.config.device_id, "conversationId":id,
        "draftId":draft_id, "revision":current.as_ref().map_or(0, |s| s.cursor),
    });
    if reshare {
        input["reshare"] = json!(true);
    }
    api.call("beginSend", true, input)
}

pub(crate) fn send(
    api: &Api,
    id: &str,
    descriptor: &Descriptor,
    supports_atomic_begin: bool,
    supports_application_publish: bool,
    copies: &[crate::history::Copy],
) -> Result<(), MlsError> {
    publish_descriptor(
        api,
        id,
        descriptor,
        supports_atomic_begin,
        supports_application_publish,
        false,
        copies,
    )
}

/// Publishes a sent whisp's descriptor again in the scope's active
/// conversation, adding devices that joined since (`mls.reshares`). The server
/// answers `published` when every current device can already read it.
pub(crate) fn reshare(api: &Api, id: &str, descriptor: &Descriptor) -> Result<(), MlsError> {
    publish_descriptor(api, id, descriptor, true, true, true, &[])
}

fn publish_descriptor(
    api: &Api,
    id: &str,
    descriptor: &Descriptor,
    supports_atomic_begin: bool,
    supports_application_publish: bool,
    reshare: bool,
    copies: &[crate::history::Copy],
) -> Result<(), MlsError> {
    let c = api.config;
    let (mut current, recovered) = recover(api, id)?;
    if let Some(application::Outcome::Published { draft_id }) = &recovered
        && draft_id == &descriptor.message_id
    {
        return Ok(());
    }
    if supports_application_publish
        && !matches!(recovered, Some(application::Outcome::Cancelled))
        && let Some(state) = current.as_ref()
        && application::can_send(state)?
    {
        let (advanced, pending) = application::stage(c, id, state, descriptor, reshare, copies)?;
        let (state, outcome) = application::publish(api, id, advanced, pending)?;
        if matches!(outcome, application::Outcome::Published { .. }) {
            return Ok(());
        }
        // The rejection is durably tombstoned on the server. Preserve the
        // consumed sender generation and use the membership/refresh path.
        current = Some(state);
    }
    let (current, operation) = if supports_atomic_begin {
        // Settling a staged append and retiring a Welcome must precede any
        // publication check. An unchanged durable state needs no network sync.
        let result = match begin_send(api, id, &descriptor.message_id, &current, reshare) {
            Err(MlsError::Request { status: 409, .. }) => {
                // Another sender advanced the group, or this device still needs
                // its Welcome. Synchronize once, then retry the atomic check.
                (current, _) = sync(api, id, Some(&descriptor.message_id))?;
                begin_send(api, id, &descriptor.message_id, &current, reshare)?
            }
            result => result?,
        };
        match result {
            BeginSend::Published {
                retained_message_ids,
            } => {
                if let Some(state) = &mut current {
                    retain_descriptors(c, id, state, retained_message_ids)?;
                }
                return Ok(());
            }
            BeginSend::Operation {
                operation,
                retained_message_ids,
            } => {
                if let Some(state) = &mut current {
                    retain_descriptors(c, id, state, retained_message_ids)?;
                }
                (current, operation)
            }
        }
    } else {
        let (current, published) = sync(api, id, Some(&descriptor.message_id))?;
        // Older backends omit the receipt and need the separate query.
        let published = match published {
            Some(published) => published,
            None => api.call::<bool>(
                "descriptorPublished",
                false,
                json!({"deviceId":c.device_id,"draftId":descriptor.message_id,"conversationId":id}),
            )?,
        };
        if published {
            return Ok(());
        }
        let operation: Operation = api.call("begin", true, json!({"deviceId":c.device_id,"conversationId":id,"revision":current.as_ref().map_or(0, |s| s.cursor)}))?;
        (current, operation)
    };
    let ciphersuite = suite::parse(operation.ciphersuite)?;
    pin(&c.root, &operation.members, ciphersuite)?;
    let client = match &current {
        Some(s) => restore_conversation(c, id, &s.snapshot)?,
        None => restore(
            c,
            &read(&format!("{}/identity.age", c.root.trim_end_matches('/')))?,
        )?,
    };
    if current.is_none() {
        suite::verify_suite(c, ciphersuite, &operation.members)?;
        client.create_group_with(id.as_bytes().to_vec(), ciphersuite)?;
    } else if client.ciphersuite()? != ciphersuite {
        return Err(suite::mismatch());
    }
    let mut roster = current.as_ref().map_or_else(
        || {
            operation
                .members
                .iter()
                .filter(|m| m.device_id == c.device_id)
                .cloned()
                .collect()
        },
        |s| s.members.clone(),
    );
    let mut commits = Vec::new();
    let mut welcomes = Vec::new();
    let removed: Vec<String> = roster
        .iter()
        .filter(|member| {
            !operation
                .members
                .iter()
                .any(|m| m.device_id == member.device_id)
        })
        .map(|member| member.device_id.clone())
        .collect();
    if !removed.is_empty() {
        let data = encode_base64(client.remove_members(removed.clone())?);
        let removed_set: HashSet<&str> = removed.iter().map(String::as_str).collect();
        roster.retain(|m| !removed_set.contains(m.device_id.as_str()));
        commits.push(json!({"data":data,"members":roster}));
    }
    if !operation.packages.is_empty() {
        let invitation = client.add_members(
            operation
                .packages
                .iter()
                .map(|p| decode_base64(p.data.clone()))
                .collect::<Result<_, _>>()?,
        )?;
        for p in &operation.packages {
            roster.push(Member {
                device_id: p.device_id.clone(),
                user_id: p.user_id.clone(),
                signature_key: p.signature_key.clone(),
            });
            welcomes.push(json!({"keyPackageId":p.key_package_id,"commitIndex":commits.len()}));
        }
        verify(&client, id, &roster)?;
        commits.push(json!({"data":encode_base64(invitation.commit),"members":roster,"welcome":encode_base64(invitation.welcome)}));
    }
    verify(&client, id, &operation.members)?;
    commits.push(json!({"data":encode_base64(client.update_keys()?),"members":operation.members}));
    let ciphertext = encode_base64(client.encrypt(
        serde_json::to_vec(descriptor).map_err(|_| MlsError::protocol("descriptor encoding"))?,
    )?);
    let mut descriptors = current
        .as_ref()
        .map_or_else(BTreeMap::new, |s| s.descriptors.clone());
    if operation.members.iter().all(|m| m.user_id == c.user_id) {
        descriptors.insert(descriptor.message_id.clone(), descriptor.clone());
    }
    let next = State {
        snapshot: encode_base64(client.export_state(c.storage_key.clone())?),
        cursor: current.as_ref().map_or(0, |s| s.cursor) + commits.len() as u64 + 1,
        members: operation.members,
        descriptors,
        welcome_key_package_id: None,
        last_key_update: Some(application::now()?),
        sent_since_key_update: 1,
        outgoing: current
            .as_ref()
            .map_or_else(BTreeMap::new, |s| s.outgoing.clone()),
    };
    save(
        c,
        id,
        &Record {
            current,
            pending: Some(Pending::Commit {
                operation_id: operation.operation_id.clone(),
                next: next.clone(),
            }),
        },
    )?;
    let mut append = json!({"deviceId":c.device_id,"operationId":operation.operation_id,"draftId":descriptor.message_id,"commits":commits,"welcomes":welcomes,"ciphertext":ciphertext});
    if !copies.is_empty() {
        append["receiptCopies"] = json!(copies);
    }
    if reshare {
        append["reshare"] = json!(true);
    }
    let result: Revision = api.call("append", true, append)?;
    if result.revision != Some(next.cursor) {
        return Err(MlsError::protocol("accepted MLS revision verification"));
    }
    if ciphersuite.is_post_quantum() {
        suite::record(c, ciphersuite, &next.members)?;
    }
    save(
        c,
        id,
        &Record {
            current: Some(next),
            pending: None,
        },
    )
}

fn sync_native_conversation_inner(
    config: &SendConfig,
    conversation_id: &str,
) -> Result<String, MlsError> {
    let (current, _) = sync(&Api::new(config)?, conversation_id, None)?;
    serde_json::to_string(&current.map(|s| s.descriptors))
        .map_err(|_| MlsError::protocol("received descriptor encoding"))
}

fn forget_native_descriptor_inner(
    config: &SendConfig,
    conversation_id: &str,
    message_id: &str,
) -> Result<(), MlsError> {
    let api = Api::new(config)?;
    if let (Some(mut current), _) = recover(&api, conversation_id)? {
        if current.descriptors.remove(message_id).is_none() {
            return Ok(());
        }
        save(
            config,
            conversation_id,
            &Record {
                current: Some(current),
                pending: None,
            },
        )?;
    }
    Ok(())
}

/// Synchronizes one conversation while the caller keeps `lease` alive on the
/// blocking thread (cancellation-safe).
pub fn sync_native_conversation_locked(
    lease: &DeviceLease,
    config: &str,
    conversation_id: &str,
) -> Result<String, MlsError> {
    let config = SendConfig::parse(config)?;
    lease.verify_root(&config.root)?;
    sync_native_conversation_inner(&config, conversation_id)
}

/// Reads one cached authenticated descriptor while the caller keeps `lease`
/// alive on the blocking thread (cancellation-safe).
pub fn read_native_descriptor_locked(
    lease: &DeviceLease,
    config: &str,
    conversation_id: &str,
    message_id: &str,
) -> Result<Option<String>, MlsError> {
    let config = SendConfig::parse(config)?;
    lease.verify_root(&config.root)?;
    cached_descriptor(&config, conversation_id, message_id)
}

/// Reads multiple cached authenticated descriptors while the caller keeps
/// `lease` alive on the blocking thread (cancellation-safe).
pub fn read_native_descriptors_locked(
    lease: &DeviceLease,
    config: &str,
    conversation_id: &str,
    message_ids: &[String],
) -> Result<Vec<Option<String>>, MlsError> {
    let config = SendConfig::parse(config)?;
    lease.verify_root(&config.root)?;
    cached_descriptors(&config, conversation_id, message_ids)
}

/// Retires one consumed descriptor while the caller keeps `lease` alive on the
/// blocking thread (cancellation-safe).
pub fn forget_native_descriptor_locked(
    lease: &DeviceLease,
    config: &str,
    conversation_id: &str,
    message_id: &str,
) -> Result<(), MlsError> {
    let config = SendConfig::parse(config)?;
    lease.verify_root(&config.root)?;
    forget_native_descriptor_inner(&config, conversation_id, message_id)
}

/// Recovers one lost or unreadable conversation while the caller keeps `lease`
/// alive on the blocking thread (cancellation-safe).
pub fn recover_native_conversation_locked(
    lease: &DeviceLease,
    config: &str,
    conversation_id: &str,
) -> Result<bool, MlsError> {
    let config = SendConfig::parse(config)?;
    lease.verify_root(&config.root)?;
    recover_conversation(&Api::new(&config)?, conversation_id)
}

/// The caller holds its device lease, shared with native sends, across this call.
#[uniffi::export(async_runtime = "tokio")]
pub async fn sync_native_conversation(
    config: String,
    conversation_id: String,
) -> Result<String, MlsError> {
    tokio::task::spawn_blocking(move || {
        let config = SendConfig::parse(&config)?;
        sync_native_conversation_inner(&config, &conversation_id)
    })
    .await
    .map_err(|_| MlsError::protocol("conversation synchronization worker"))?
}

/// Reads only previously authenticated, durably stored application data. The
/// caller holds its device lease and must freshly authorize the delivery (device,
/// account, current conversation access and unread status) before using the key.
#[uniffi::export(async_runtime = "tokio")]
pub async fn read_native_descriptor(
    config: String,
    conversation_id: String,
    message_id: String,
) -> Result<Option<String>, MlsError> {
    tokio::task::spawn_blocking(move || {
        cached_descriptor(&SendConfig::parse(&config)?, &conversation_id, &message_id)
    })
    .await
    .map_err(|_| MlsError::protocol("cached descriptor worker"))?
}
/// `read_native_descriptor` for several whisps of one conversation, in
/// `message_ids` order, reading and decrypting its state once. Rust callers
/// only; the caller holds its device lease.
pub async fn read_native_descriptors(
    config: String,
    conversation_id: String,
    message_ids: Vec<String>,
) -> Result<Vec<Option<String>>, MlsError> {
    tokio::task::spawn_blocking(move || {
        cached_descriptors(&SendConfig::parse(&config)?, &conversation_id, &message_ids)
    })
    .await
    .map_err(|_| MlsError::protocol("cached descriptor worker"))?
}
/// The caller holds its device lease, including when a receipt races a native send.
#[uniffi::export(async_runtime = "tokio")]
pub async fn forget_native_descriptor(
    config: String,
    conversation_id: String,
    message_id: String,
) -> Result<(), MlsError> {
    tokio::task::spawn_blocking(move || {
        let config = SendConfig::parse(&config)?;
        forget_native_descriptor_inner(&config, &conversation_id, &message_id)
    })
    .await
    .map_err(|_| MlsError::protocol("descriptor retirement worker"))?
}

#[cfg(test)]
#[path = "conversation_tests.rs"]
mod tests;

#[cfg(test)]
#[path = "conversation_application_tests.rs"]
mod application_tests;

#[cfg(test)]
#[path = "conversation_suite_tests.rs"]
mod suite_tests;
