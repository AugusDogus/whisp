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

/// Every device ID that has been a member of a post-quantum group this device
/// created or joined. Device capabilities only grow, so none of them can
/// legitimately be classical-only, whatever conversation or user set it is in.
type Pins = BTreeSet<String>;

/// Builds before the device-level pin stored the same device IDs per user set.
#[derive(serde::Deserialize)]
#[serde(untagged)]
enum Stored {
    Devices(Pins),
    Scoped(BTreeMap<String, Pins>),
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
        Stored::Devices(pins) => Ok(pins),
        Stored::Scoped(scopes) => Ok(scopes.into_values().flatten().collect()),
    }
}

/// Remembers that these devices shared a post-quantum group.
pub(super) fn record(c: &SendConfig, members: &[Member]) -> Result<(), MlsError> {
    let _pins = exclusive()?;
    let mut pins = load(c)?;
    let before = pins.len();
    pins.extend(members.iter().map(|m| m.device_id.clone()));
    if pins.len() == before {
        return Ok(());
    }
    let text =
        serde_json::to_string(&pins).map_err(|_| MlsError::protocol("suite pin encoding"))?;
    write_private_file(
        path(c),
        encode_base64(seal_local(text, c.storage_key.clone())?),
    )
}

/// A classical group is only legitimate when it includes a device that was
/// never in a post-quantum group: only such a device can be classical-only.
/// Pinning devices rather than user sets keeps removals (or a new group over
/// the same devices) from reopening a downgrade.
pub(super) fn verify_classical(c: &SendConfig, members: &[Member]) -> Result<(), MlsError> {
    let pinned = {
        let _pins = exclusive()?;
        load(c)?
    };
    if members.iter().any(|m| !pinned.contains(&m.device_id)) {
        return Ok(());
    }
    Err(MlsError::Protocol {
        operation: "post-quantum downgrade verification".into(),
        recovery: "Every device in this conversation already used post-quantum encryption, and the server asked for classical encryption without adding a device. Nothing was sent and local state is unchanged. Retry later; if it persists, report it.".into(),
    })
}
