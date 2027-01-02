//! Photo or video, for whisps this device sent. The server stores encrypted
//! whisps without a media type, so this record is what keeps an unopened sent
//! whisp shown as a photo or video once its send job is gone (delivered jobs
//! are removed from the send journal). Entries last [`MAX_AGE`], as the
//! removed Expo app kept its saved types (`MEDIA_KIND_MAX_AGE` in git history).
use crate::{CoreError, MediaKind, OutboxItem, OutboxStatus, session::unix_ms};
use serde::{Deserialize, Serialize};
use std::{
    collections::HashMap,
    fs,
    path::Path,
    time::{Duration, SystemTime, UNIX_EPOCH},
};

const MAX_AGE: Duration = Duration::from_secs(90 * 24 * 60 * 60);

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct Entry {
    kind: MediaKind,
    sent_at_ms: u64,
}

/// Media kinds of sent whisps, by message ID (the send job's ID).
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub(crate) struct SentKinds(HashMap<String, Entry>);

impl SentKinds {
    pub(crate) fn kind(&self, message_id: &str) -> Option<MediaKind> {
        self.0.get(message_id).map(|entry| entry.kind)
    }

    /// Records every sent job of `jobs` younger than [`MAX_AGE`] at `now`,
    /// and drops older entries. Returns whether anything changed.
    pub(crate) fn update(&mut self, jobs: &[OutboxItem], now: SystemTime) -> bool {
        let oldest = unix_ms(now).saturating_sub(unix_ms(UNIX_EPOCH + MAX_AGE));
        let before = self.0.len();
        self.0.retain(|_, entry| entry.sent_at_ms >= oldest);
        let mut changed = self.0.len() != before;
        for job in jobs.iter().filter(|job| job.status == OutboxStatus::Sent) {
            let sent_at_ms = unix_ms(job.created_at);
            if sent_at_ms >= oldest && !self.0.contains_key(&job.job_id) {
                let entry = Entry {
                    kind: job.media_kind,
                    sent_at_ms,
                };
                self.0.insert(job.job_id.clone(), entry);
                changed = true;
            }
        }
        changed
    }

    /// Records verified media kinds (sent or received) younger than [`MAX_AGE`]
    /// at `now`, dropping older entries. Returns whether anything changed.
    pub(crate) fn record_entries(
        &mut self,
        entries: &[(String, MediaKind, SystemTime)],
        now: SystemTime,
    ) -> bool {
        let oldest = unix_ms(now).saturating_sub(unix_ms(UNIX_EPOCH + MAX_AGE));
        let before = self.0.len();
        self.0.retain(|_, entry| entry.sent_at_ms >= oldest);
        let mut changed = self.0.len() != before;
        for (message_id, kind, at) in entries {
            let sent_at_ms = unix_ms(*at);
            if sent_at_ms >= oldest && !self.0.contains_key(message_id) {
                self.0.insert(
                    message_id.clone(),
                    Entry {
                        kind: *kind,
                        sent_at_ms,
                    },
                );
                changed = true;
            }
        }
        changed
    }

    /// Loads `path`, records `entries` at `now`, and saves when that changed it.
    pub(crate) fn remember_entries(
        path: &Path,
        entries: &[(String, MediaKind, SystemTime)],
        now: SystemTime,
    ) -> Result<Self, CoreError> {
        let mut kinds = Self::load(path)?;
        if kinds.record_entries(entries, now) {
            kinds.save(path)?;
        }
        Ok(kinds)
    }

    /// The saved record at `path`. A missing file is empty, and so is an
    /// unreadable one: losing it only loses photo/video colors, and the next
    /// save replaces it.
    pub(crate) fn load(path: &Path) -> Result<Self, CoreError> {
        match fs::read_to_string(path) {
            Ok(text) => Ok(serde_json::from_str(&text).unwrap_or_default()),
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => Ok(Self::default()),
            Err(error) => Err(CoreError::storage("sent media kinds read", error)),
        }
    }

    /// Atomic (temp file and rename), private to the app.
    pub(crate) fn save(&self, path: &Path) -> Result<(), CoreError> {
        if let Some(directory) = path.parent() {
            fs::create_dir_all(directory)
                .map_err(|e| CoreError::storage("sent media kinds directory", e))?;
        }
        let text = serde_json::to_string(self)
            .map_err(|e| CoreError::storage("sent media kinds encoding", e))?;
        whisp_mls::write_private_file(path.to_string_lossy().into_owned(), text)
            .map_err(|e| CoreError::storage("sent media kinds write", e))
    }

    /// Loads `path`, records `jobs` at `now`, and saves when that changed it.
    pub(crate) fn remember(
        path: &Path,
        jobs: &[OutboxItem],
        now: SystemTime,
    ) -> Result<Self, CoreError> {
        let mut kinds = Self::load(path)?;
        if kinds.update(jobs, now) {
            kinds.save(path)?;
        }
        Ok(kinds)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::FailureReason;

    const T0: u64 = 1_700_000_000_000;

    fn at(ms: u64) -> SystemTime {
        UNIX_EPOCH + Duration::from_millis(ms)
    }

    fn job(id: &str, sent: u64, kind: MediaKind, status: OutboxStatus) -> OutboxItem {
        OutboxItem {
            job_id: id.into(),
            media_kind: kind,
            recipient_ids: vec!["a".into()],
            created_at: at(sent),
            status,
            group_id: None,
            recipients: Vec::new(),
        }
    }

    #[test]
    fn keeps_sent_jobs_for_thirty_days() {
        let mut kinds = SentKinds::default();
        let failed = OutboxStatus::Failed {
            reason: "x".into(),
            failure: FailureReason::Unknown,
        };
        assert!(kinds.update(
            &[
                job("video", T0, MediaKind::Video, OutboxStatus::Sent),
                job("failed", T0, MediaKind::Photo, failed),
            ],
            at(T0),
        ));
        assert_eq!(kinds.kind("video"), Some(MediaKind::Video));
        assert_eq!(kinds.kind("failed"), None);

        // Two days later the job is gone from the journal; the kind stays.
        assert!(!kinds.update(&[], at(T0 + 2 * 24 * 60 * 60 * 1000)));
        assert_eq!(kinds.kind("video"), Some(MediaKind::Video));

        let expired = T0 + u64::try_from(MAX_AGE.as_millis()).expect("ms") + 1;
        assert!(kinds.update(&[], at(expired)));
        assert_eq!(kinds.kind("video"), None);
        // A sent job older than that is not recorded again.
        assert!(!kinds.update(
            &[job("video", T0, MediaKind::Video, OutboxStatus::Sent)],
            at(expired),
        ));
    }

    #[test]
    fn survives_a_restart_and_tolerates_a_garbled_file() {
        let directory = tempfile::tempdir().expect("dir");
        let path = directory.path().join("account").join("sent-kinds.json");
        let jobs = [job("photo", T0, MediaKind::Photo, OutboxStatus::Sent)];
        SentKinds::remember(&path, &jobs, at(T0)).expect("remember");
        let restored = SentKinds::remember(&path, &[], at(T0 + 1)).expect("restore");
        assert_eq!(restored.kind("photo"), Some(MediaKind::Photo));

        fs::write(&path, "not json").expect("garble");
        assert_eq!(SentKinds::load(&path).expect("load"), SentKinds::default());
    }
}
