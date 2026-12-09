//! Whisps this account sent (`messages.outbox`): server-side history, as
//! opposed to the local send journal (`outbox()`).
use crate::{CoreError, MediaKind, WhispCore};
use serde::Deserialize;
use std::time::SystemTime;

/// A whisp you sent that the server still knows about.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct SentWhisp {
    /// Equals the `job_id` of the send job that produced it.
    pub message_id: String,
    pub group_id: Option<String>,
    pub sent_at: SystemTime,
    /// From the stored MIME type for legacy whisps, or from this device's send
    /// job or saved kind (`sent_kinds.rs`, 30 days); `None` otherwise
    /// (encrypted media type is private).
    pub media_kind: Option<MediaKind>,
    /// Every recipient opened it (the server retired the message).
    pub opened_by_all: bool,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct MessageRow {
    id: String,
    group_id: Option<String>,
    mime_type: Option<String>,
    created_at: i64,
    deleted_at: Option<i64>,
}

#[uniffi::export(async_runtime = "tokio")]
impl WhispCore {
    /// Your sent whisps, newest first.
    pub async fn sent_whisps(&self) -> Result<Vec<SentWhisp>, CoreError> {
        let session = self.active_session().await?;
        let rows = self
            .api
            .query::<Vec<MessageRow>>(&session.cookie, "messages.outbox", None)
            .await;
        let rows = self.authorized(&session, rows).await?;
        let jobs = self.outbox.latest().unwrap_or_default();
        let kinds = self
            .sent_kinds
            .lock()
            .map(|kinds| kinds.clone())
            .unwrap_or_default();
        let mut sent: Vec<SentWhisp> = rows
            .into_iter()
            .map(|row| SentWhisp {
                media_kind: crate::inbox::media_kind(row.mime_type.as_deref()).or_else(|| {
                    jobs.iter()
                        .find(|job| job.job_id == row.id)
                        .map(|job| job.media_kind)
                        .or_else(|| kinds.kind(&row.id))
                }),
                message_id: row.id,
                group_id: row.group_id,
                sent_at: crate::timestamp::system_time(row.created_at),
                opened_by_all: row.deleted_at.is_some(),
            })
            .collect();
        sent.sort_by_key(|whisp| std::cmp::Reverse(whisp.sent_at));
        Ok(sent)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{
        secure_store::tests::MemoryStore,
        test_server::{MockServer, Response, core_at, sign_in},
    };
    use serde_json::json;

    #[tokio::test]
    async fn sent_whisps_decode_history_newest_first() {
        let server = MockServer::start(|request| match request.path.as_str() {
            "/api/trpc/messages.outbox" => Response::trpc(
                json!([
                    {"id": "m1", "senderId": "user-1", "groupId": null, "fileUrl": "https://x/1",
                     "fileKey": null, "mimeType": "video/mp4", "thumbhash": null,
                     "createdAt": "2024-01-01T00:00:00.000Z", "deletedAt": "2024-01-02T00:00:00.000Z"},
                    {"id": "m2", "senderId": "user-1", "groupId": "g1", "fileUrl": "https://x/2",
                     "fileKey": null, "mimeType": "application/vnd.whisp.mls.v1", "thumbhash": null,
                     "createdAt": "2024-02-01T00:00:00.000Z", "deletedAt": null}
                ]),
                Some(json!({"values": {
                    "0.createdAt": ["Date"], "0.deletedAt": ["Date"], "1.createdAt": ["Date"]
                }})),
            ),
            _ => Response::json(404, &serde_json::Value::Null),
        });
        let root = tempfile::tempdir().expect("temp dir");
        let store = MemoryStore::default();
        sign_in(&store);
        let core = core_at(&server, root.path(), &store);
        let sent = core.sent_whisps().await.expect("sent");
        assert_eq!(sent.len(), 2);
        assert_eq!(sent[0].message_id, "m2");
        assert_eq!(sent[0].group_id.as_deref(), Some("g1"));
        assert_eq!(sent[0].media_kind, None);
        assert!(!sent[0].opened_by_all);
        assert_eq!(sent[1].media_kind, Some(MediaKind::Video));
        assert!(sent[1].opened_by_all);
    }
}
