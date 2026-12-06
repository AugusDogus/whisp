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

/// Scope key: the sorted distinct users of a roster, independent of the
/// server's conversation IDs, so a replacement conversation maps to it too.
type Pins = BTreeMap<String, BTreeSet<String>>;

fn path(c: &SendConfig) -> String {
    format!("{}/suite-pins.age", c.root.trim_end_matches('/'))
}

fn scope(members: &[Member]) -> Result<String, MlsError> {
    let users: BTreeSet<_> = members.iter().map(|m| m.user_id.as_str()).collect();
    serde_json::to_string(&users).map_err(|_| MlsError::protocol("suite pin scope encoding"))
}

fn load(c: &SendConfig) -> Result<Pins, MlsError> {
    if !std::path::Path::new(&path(c)).exists() {
        return Ok(Pins::new());
    }
    let text = open_local(decode_base64(read(&path(c))?)?, c.storage_key.clone())?;
    serde_json::from_str(&text).map_err(|_| MlsError::protocol("suite pin decoding"))
}

/// Remembers that these devices shared a post-quantum group.
pub(super) fn record(c: &SendConfig, members: &[Member]) -> Result<(), MlsError> {
    let mut pins = load(c)?;
    let devices = pins.entry(scope(members)?).or_default();
    let before = devices.len();
    devices.extend(members.iter().map(|m| m.device_id.clone()));
    if devices.len() == before {
        return Ok(());
    }
    let text =
        serde_json::to_string(&pins).map_err(|_| MlsError::protocol("suite pin encoding"))?;
    write_private_file(
        path(c),
        encode_base64(seal_local(text, c.storage_key.clone())?),
    )
}

/// A scope that went post-quantum may only become classical when a device
/// that was never in its post-quantum group joins; device capabilities only
/// grow, so only a newly added device can be classical-only.
pub(super) fn verify_classical(c: &SendConfig, members: &[Member]) -> Result<(), MlsError> {
    let pins = load(c)?;
    let Some(pinned) = pins.get(&scope(members)?) else {
        return Ok(());
    };
    if members.iter().any(|m| !pinned.contains(&m.device_id)) {
        return Ok(());
    }
    Err(MlsError::Protocol {
        operation: "post-quantum downgrade verification".into(),
        recovery: "This conversation already used post-quantum encryption, and the server asked for classical encryption without adding a device. Nothing was sent and local state is unchanged. Retry later; if it persists, report it.".into(),
    })
}
