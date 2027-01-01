//! Keys of sent whisps a recipient has not opened yet. The sending device keeps
//! each descriptor (the media key, never the media) so it can publish it again
//! for a recipient's newer device (`mls.reshares`). The server lists which keys
//! are still needed; the rest are deleted. Sealed with the device storage key.
use crate::device_lock::DeviceLease;
use crate::{
    MlsError,
    conversation::{self, Descriptor},
    send_api::{Api, SendConfig},
    send_job, *,
};
use serde::Deserialize;
use serde_json::json;
use std::{collections::HashSet, fs, path::PathBuf};

fn directory(c: &SendConfig) -> PathBuf {
    std::path::Path::new(&c.root).join("held")
}

fn path(c: &SendConfig, id: &str) -> Result<PathBuf, MlsError> {
    uuid::Uuid::parse_str(id).map_err(|_| MlsError::protocol("held key ID validation"))?;
    Ok(directory(c).join(format!("{id}.age")))
}

/// Keeps a published descriptor. The caller holds the device lease.
pub(crate) fn hold(c: &SendConfig, descriptor: &Descriptor) -> Result<(), MlsError> {
    let path = path(c, &descriptor.message_id)?;
    fs::create_dir_all(directory(c)).map_err(|_| MlsError::protocol("held key directory"))?;
    write_private_file(
        path.to_string_lossy().into_owned(),
        encode_base64(seal_local(
            serde_json::to_string(descriptor)
                .map_err(|_| MlsError::protocol("held key encoding"))?,
            c.storage_key.clone(),
        )?),
    )
}

fn load(c: &SendConfig, id: &str) -> Result<Option<Descriptor>, MlsError> {
    let encoded = match fs::read_to_string(path(c, id)?) {
        Ok(encoded) => encoded,
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => return Ok(None),
        Err(_) => return Err(MlsError::protocol("held key read")),
    };
    let descriptor: Descriptor =
        serde_json::from_str(&open_local(decode_base64(encoded)?, c.storage_key.clone())?)
            .map_err(|_| MlsError::protocol("held key decoding"))?;
    if descriptor.message_id != id || descriptor.sender_id != c.user_id {
        return Err(MlsError::protocol("held key validation"));
    }
    Ok(Some(descriptor))
}

fn release(c: &SendConfig, id: &str) -> Result<(), MlsError> {
    match fs::remove_file(path(c, id)?) {
        Ok(()) => Ok(()),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(()),
        Err(_) => Err(MlsError::protocol("held key removal")),
    }
}

fn ids(c: &SendConfig) -> Result<Vec<String>, MlsError> {
    let entries = match fs::read_dir(directory(c)) {
        Ok(entries) => entries,
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => return Ok(Vec::new()),
        Err(_) => return Err(MlsError::protocol("held key listing")),
    };
    Ok(entries
        .filter_map(Result::ok)
        .filter_map(|entry| {
            let name = entry.file_name().into_string().ok()?;
            let id = name.strip_suffix(".age")?;
            uuid::Uuid::parse_str(id).ok()?;
            Some(id.to_owned())
        })
        .collect())
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Reshare {
    message_id: String,
    conversation_id: String,
}

#[derive(Deserialize)]
struct Pending {
    held: Vec<String>,
    reshare: Vec<Reshare>,
}

/// Limit network work per activation, after skipping keys Expo never kept.
const RESHARES_PER_CALL: usize = 20;

impl Pending {
    fn available<'a>(&'a self, held: &[String]) -> impl Iterator<Item = &'a Reshare> {
        let local: HashSet<_> = held.iter().collect();
        self.reshare
            .iter()
            .filter(move |item| local.contains(&item.message_id))
            .take(RESHARES_PER_CALL)
    }
}

/// Shares held keys while the caller keeps `lease` alive on the blocking thread
/// (cancellation-safe).
pub fn reshare_held_whisps_locked(lease: &DeviceLease, config: &str) -> Result<u32, MlsError> {
    let config = SendConfig::parse(config)?;
    lease.verify_root(&config.root)?;
    reshare_held(&config)
}

/// Shares held keys with recipients' newer devices and deletes keys no
/// recipient still needs. Returns how many whisps it shared. Makes no request
/// when nothing is held. Each reshare in this batch is attempted; the first failure is
/// returned after the others ran. The caller holds the device lease.
#[uniffi::export(async_runtime = "tokio")]
pub async fn reshare_held_whisps(config: String) -> Result<u32, MlsError> {
    tokio::task::spawn_blocking(move || reshare_held(&SendConfig::parse(&config)?))
        .await
        .map_err(|_| MlsError::protocol("held key resharing worker"))?
}

pub(crate) fn reshare_held(c: &SendConfig) -> Result<u32, MlsError> {
    let held = ids(c)?;
    if held.is_empty() {
        return Ok(0);
    }
    let api = Api::new(c)?;
    let pending: Pending = match api.call("reshares", false, json!({"deviceId": c.device_id})) {
        // A server without resharing: keep the keys for a later one.
        Err(MlsError::Request { status: 404, .. }) => return Ok(0),
        result => result?,
    };
    let needed: HashSet<_> = pending.held.iter().collect();
    for id in &held {
        // A send still uploading is not on the server's list yet.
        if !needed.contains(id) && !send_job::job_exists(c, id) {
            release(c, id)?;
        }
    }
    let mut shared = 0;
    let mut failure = None;
    for item in pending.available(&held) {
        let descriptor = match load(c, &item.message_id) {
            Ok(Some(descriptor)) => descriptor,
            Ok(None) => continue,
            Err(error) => {
                failure.get_or_insert(error);
                continue;
            }
        };
        match conversation::reshare(&api, &item.conversation_id, &descriptor) {
            Ok(()) => shared += 1,
            Err(MlsError::ConversationStateLost {
                conversation_id,
                reason,
            }) => {
                // Retire the broken session so subsequent sends and reshares use a
                // fresh conversation without wiping the device identity.
                let _ = conversation::recover_conversation(&api, &conversation_id);
                failure.get_or_insert(MlsError::ConversationStateLost {
                    conversation_id,
                    reason,
                });
            }
            Err(error) => {
                failure.get_or_insert(error);
            }
        }
    }
    match failure {
        Some(error) => Err(error),
        None => Ok(shared),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_local_keys_count_toward_the_reshare_limit() {
        let held: Vec<_> = (0..41).map(|i| i.to_string()).collect();
        let pending = Pending {
            reshare: held
                .iter()
                .map(|id| Reshare {
                    message_id: id.clone(),
                    conversation_id: "conversation".into(),
                })
                .collect(),
            held,
        };
        let local = &pending.held[20..];
        let batch: Vec<_> = pending
            .available(local)
            .map(|item| item.message_id.clone())
            .collect();
        assert_eq!(batch, local[..20]);
    }
}
