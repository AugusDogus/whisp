//! Conversation ciphersuite checks and the local post-quantum downgrade pin.
//! See docs/native/pq-mls.md ("Downgrade resistance").
use super::{Member, read};
use crate::send_api::SendConfig;
use crate::{
    MlsCiphersuite, MlsError, decode_base64, encode_base64, open_local, seal_local,
    write_private_file,
};
use std::collections::{BTreeMap, BTreeSet};

/// Servers that predate ciphersuites omit the field; their groups are classical.
pub(super) fn parse(codepoint: Option<u16>) -> Result<MlsCiphersuite, MlsError> {
    match codepoint {
        None => Ok(MlsCiphersuite::Classical),
        Some(codepoint) => MlsCiphersuite::from_codepoint(codepoint)
            .ok_or_else(|| MlsError::protocol("conversation ciphersuite recognition")),
    }
}

pub(super) fn mismatch() -> MlsError {
    MlsError::protocol("conversation ciphersuite verification")
}

/// Highest post-quantum suite each device ID has shared in a group this device
/// created or joined. Device capabilities only grow, so none of them can
/// legitimately drop to a lower suite, whatever conversation or user set it is in.
type Pins = BTreeMap<String, MlsCiphersuite>;

/// Builds before CNSA 2.0 stored device IDs as a set (all `PostQuantum`), and
/// earlier builds stored them per user set.
#[derive(serde::Deserialize)]
#[serde(untagged)]
enum Stored {
    Suites(BTreeMap<String, u16>),
    Devices(BTreeSet<String>),
    Scoped(BTreeMap<String, BTreeSet<String>>),
}

fn path(c: &SendConfig) -> String {
    format!("{}/suite-pins.age", c.root.trim_end_matches('/'))
}

/// Serializes every read and replacement of the pin file in this process.
/// Conversations of one send publish in parallel (`publish_all`), so without
/// it two records could each extend the same old set and drop the other's
/// devices. Other processes are excluded by the device lease.
fn exclusive() -> Result<std::sync::MutexGuard<'static, ()>, MlsError> {
    static PINS: std::sync::Mutex<()> = std::sync::Mutex::new(());
    PINS.lock().map_err(|_| MlsError::Protocol {
        operation: "post-quantum pin lock".into(),
        recovery:
            "An earlier pin update stopped unexpectedly. Nothing was sent; restart whisp and retry."
                .into(),
    })
}

fn load(c: &SendConfig) -> Result<Pins, MlsError> {
    if !std::path::Path::new(&path(c)).exists() {
        return Ok(Pins::new());
    }
    let text = open_local(decode_base64(read(&path(c))?)?, c.storage_key.clone())?;
    match serde_json::from_str(&text).map_err(|_| MlsError::protocol("suite pin decoding"))? {
        Stored::Suites(map) => map
            .into_iter()
            .map(|(id, code)| {
                let suite = MlsCiphersuite::from_codepoint(code)
                    .ok_or_else(|| MlsError::protocol("suite pin decoding"))?;
                Ok((id, suite))
            })
            .collect(),
        Stored::Devices(pins) => Ok(pins
            .into_iter()
            .map(|id| (id, MlsCiphersuite::PostQuantum))
            .collect()),
        Stored::Scoped(scopes) => Ok(scopes
            .into_values()
            .flatten()
            .map(|id| (id, MlsCiphersuite::PostQuantum))
            .collect()),
    }
}

/// Remembers that these devices shared a post-quantum group of `suite`.
pub(super) fn record(
    c: &SendConfig,
    suite: MlsCiphersuite,
    members: &[Member],
) -> Result<(), MlsError> {
    if !suite.is_post_quantum() {
        return Ok(());
    }
    let _pins = exclusive()?;
    let mut pins = load(c)?;
    let mut changed = false;
    for member in members {
        match pins.get(&member.device_id) {
            Some(existing) if existing.rank() >= suite.rank() => (),
            _ => {
                pins.insert(member.device_id.clone(), suite);
                changed = true;
            }
        }
    }
    if !changed {
        return Ok(());
    }
    let encoded: BTreeMap<&String, u16> = pins
        .iter()
        .map(|(id, suite)| (id, suite.codepoint()))
        .collect();
    let text =
        serde_json::to_string(&encoded).map_err(|_| MlsError::protocol("suite pin encoding"))?;
    write_private_file(
        path(c),
        encode_base64(seal_local(text, c.storage_key.clone())?),
    )
}

/// Lowering a group's suite is only legitimate when it includes a device that
/// was never pinned above `suite`: only such a device can lack the higher
/// suite. Pinning devices rather than user sets keeps removals (or a new group
/// over the same devices) from reopening a downgrade.
pub(super) fn verify_suite(
    c: &SendConfig,
    suite: MlsCiphersuite,
    members: &[Member],
) -> Result<(), MlsError> {
    let pinned = {
        let _pins = exclusive()?;
        load(c)?
    };
    if members.iter().any(|m| {
        pinned
            .get(&m.device_id)
            .is_none_or(|p| p.rank() <= suite.rank())
    }) {
        return Ok(());
    }
    Err(MlsError::Protocol {
        operation: "post-quantum downgrade verification".into(),
        recovery: "Every device in this conversation already used stronger post-quantum encryption, and the server asked for a lower suite without adding a device. Nothing was sent and local state is unchanged. Retry later; if it persists, report it.".into(),
    })
}
