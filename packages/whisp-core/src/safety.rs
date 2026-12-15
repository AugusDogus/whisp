//! Safety (`safety.*` tRPC): sharing status and content policy acceptance,
//! blocking, and reports, with the behavior of the removed Expo app
//! (`apps/expo/src/components/terms-acceptance.tsx`, `content-policy-screen.tsx`,
//! `safety-actions.tsx`, and `app/blocked-accounts.tsx` in git history).
use crate::{CoreError, WhispCore, friends::require_id};
use serde::Deserialize;
use serde_json::{Value, json};

/// `CONTENT_POLICY_VERSION` in `packages/validators/src/safety.ts`. The server
/// accepts only this exact version; update both together.
pub(crate) const CONTENT_POLICY_VERSION: &str = "2026-09-21.1";

/// Whether this account may share (send whisps, add friends, create groups).
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum SafetyStatus {
    Allowed,
    /// Show the content policy and call `accept_content_policy`.
    AcceptanceRequired {
        policy_version: String,
    },
    /// Sharing is suspended by moderation. Receiving still works.
    Suspended,
    /// The account no longer exists.
    Unavailable,
}

/// A user shown in safety lists.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct BlockedUser {
    pub id: String,
    pub name: String,
    pub image_url: Option<String>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum ReportReason {
    Spam,
    Harassment,
    SexualContent,
    ChildSafety,
    Violence,
    Other,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ReportRequest {
    pub user_id: String,
    pub reason: ReportReason,
    /// Optional context, trimmed, at most 2000 characters. Media is never attached.
    pub details: String,
}

#[derive(Deserialize)]
struct StatusRow {
    status: String,
}

#[derive(Deserialize)]
struct BlockedRow {
    id: String,
    name: String,
    image: Option<String>,
}

/// The content policy version this build presents and accepts.
#[uniffi::export]
pub fn content_policy_version() -> String {
    CONTENT_POLICY_VERSION.into()
}

#[whisp_core_macros::export]
impl WhispCore {
    /// Check before sharing (Expo `useSendWithTerms`) and on the terms screen.
    pub async fn safety_status(&self) -> Result<SafetyStatus, CoreError> {
        let session = self.active_session().await?;
        let row = self
            .api
            .query::<StatusRow>(&session.cookie, "safety.status", None)
            .await;
        let row = self.authorized(&session, row).await?;
        match row.status.as_str() {
            "allowed" => Ok(SafetyStatus::Allowed),
            "acceptance_required" => Ok(SafetyStatus::AcceptanceRequired {
                policy_version: CONTENT_POLICY_VERSION.into(),
            }),
            "suspended" => Ok(SafetyStatus::Suspended),
            "unavailable" => Ok(SafetyStatus::Unavailable),
            _ => Err(CoreError::ProtocolFailure {
                operation: "safety.status".into(),
                reason: "the server returned an unknown sharing status. Update whisp".into(),
            }),
        }
    }

    /// Accepts the current content policy (`content_policy_version()`).
    /// `Server(400)` means this build's policy version is outdated: update whisp.
    pub async fn accept_content_policy(&self) -> Result<(), CoreError> {
        self.safety_mutation(
            "safety.acceptPolicy",
            json!({"version": CONTENT_POLICY_VERSION}),
        )
        .await
    }

    pub async fn blocked_users(&self) -> Result<Vec<BlockedUser>, CoreError> {
        let session = self.active_session().await?;
        let rows = self
            .api
            .query::<Vec<BlockedRow>>(&session.cookie, "safety.blockedUsers", None)
            .await;
        Ok(self
            .authorized(&session, rows)
            .await?
            .into_iter()
            .map(|row| BlockedUser {
                id: row.id,
                name: row.name,
                image_url: row.image,
            })
            .collect())
    }

    /// Blocks a user: removes the friendship and hides their whisps, requests,
    /// and group whisps. Rust immediately drops them from the inbox, friends,
    /// and requests snapshots (and the delivery cache), even before the next
    /// refresh. Refresh group screens afterwards.
    pub async fn block_user(&self, user_id: String) -> Result<(), CoreError> {
        validate_user(&user_id)?;
        let epoch = self.account_epoch();
        self.safety_mutation("safety.block", json!({"userId": user_id}))
            .await?;
        self.update_lists(epoch, "blocking a user", || self.forget_user(&user_id))
            .await
    }

    /// Unblocks a user. The friendship is not restored.
    pub async fn unblock_user(&self, user_id: String) -> Result<(), CoreError> {
        validate_user(&user_id)?;
        self.safety_mutation("safety.unblock", json!({"userId": user_id}))
            .await
    }

    /// Reports a user to the whisp team. A duplicate report succeeds.
    /// `Server(429)` after the daily report limit.
    pub async fn report_user(&self, report: ReportRequest) -> Result<(), CoreError> {
        validate_user(&report.user_id)?;
        let details = report.details.trim();
        if details.encode_utf16().count() > 2000 {
            return Err(CoreError::input(
                "details",
                "must be at most 2000 characters",
            ));
        }
        let reason = match report.reason {
            ReportReason::Spam => "spam",
            ReportReason::Harassment => "harassment",
            ReportReason::SexualContent => "sexual_content",
            ReportReason::ChildSafety => "child_safety",
            ReportReason::Violence => "violence",
            ReportReason::Other => "other",
        };
        self.safety_mutation(
            "safety.report",
            json!({"userId": report.user_id, "reason": reason, "details": details}),
        )
        .await
    }
}

impl WhispCore {
    async fn safety_mutation(&self, path: &str, input: Value) -> Result<(), CoreError> {
        let session = self.active_session().await?;
        let result = self.api.mutate::<Value>(&session.cookie, path, input).await;
        self.authorized(&session, result).await.map(drop)
    }
}

fn validate_user(user_id: &str) -> Result<(), CoreError> {
    require_id("user_id", user_id)
}

#[cfg(test)]
#[path = "safety_tests.rs"]
mod tests;
