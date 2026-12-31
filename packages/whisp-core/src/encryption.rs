//! A conversation's encryption protection (`mls.encryption`), so friend and
//! group screens can show post-quantum protection and explain a downgrade.
//! See docs/native/pq-mls.md.
use crate::{CoreError, WhispCore, friends::require_id};
use serde::Deserialize;
use serde_json::json;
use whisp_mls::MlsCiphersuite;

/// The encrypted conversation to describe.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum ConversationTarget {
    /// Your direct conversation with this friend.
    Direct {
        user_id: String,
    },
    Group {
        group_id: String,
    },
}

/// How the current encrypted conversation is protected.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum ConversationEncryption {
    /// No encrypted conversation yet (or you are not in the group). The first
    /// send picks post-quantum when every device supports it.
    NotEstablished,
    /// Classical encryption: some device has never published post-quantum keys.
    Classical,
    /// Hybrid post-quantum encryption (X-Wing).
    PostQuantum,
    /// Was post-quantum; devices of these users that support classical
    /// encryption only joined, so the conversation was replaced by a classical
    /// one. Name them (for example "bea's other device uses an older whisp").
    /// Becomes `Classical` once that conversation is replaced again.
    Downgraded { classical_user_ids: Vec<String> },
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct EncryptionRow {
    ciphersuite: u16,
    downgrade: Option<DowngradeRow>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct DowngradeRow {
    classical_user_ids: Vec<String>,
}

#[whisp_core_macros::export]
impl WhispCore {
    /// The current protection of a direct or group conversation. A server
    /// without post-quantum support answers `Server(404)`: show nothing.
    pub async fn conversation_encryption(
        &self,
        target: ConversationTarget,
    ) -> Result<ConversationEncryption, CoreError> {
        let input = match &target {
            ConversationTarget::Direct { user_id } => {
                require_id("user_id", user_id)?;
                json!({"userId": user_id})
            }
            ConversationTarget::Group { group_id } => {
                require_id("group_id", group_id)?;
                json!({"groupId": group_id})
            }
        };
        let session = self.active_session().await?;
        let row = self
            .api
            .query::<Option<EncryptionRow>>(&session.cookie, "mls.encryption", Some(input))
            .await;
        let Some(row) = self.authorized(&session, row).await? else {
            return Ok(ConversationEncryption::NotEstablished);
        };
        match (
            MlsCiphersuite::from_codepoint(row.ciphersuite),
            row.downgrade,
        ) {
            (Some(MlsCiphersuite::PostQuantum | MlsCiphersuite::Cnsa), _) => {
                Ok(ConversationEncryption::PostQuantum)
            }
            (Some(MlsCiphersuite::Classical), None) => Ok(ConversationEncryption::Classical),
            (Some(MlsCiphersuite::Classical), Some(downgrade)) => {
                Ok(ConversationEncryption::Downgraded {
                    classical_user_ids: downgrade.classical_user_ids,
                })
            }
            (None, _) => Err(CoreError::ProtocolFailure {
                operation: "conversation encryption".into(),
                reason: format!(
                    "the server reported unknown ciphersuite {:#06x}; update whisp",
                    row.ciphersuite
                ),
            }),
        }
    }
}

#[cfg(test)]
#[path = "encryption_tests.rs"]
mod tests;
