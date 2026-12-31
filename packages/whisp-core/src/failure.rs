//! Stable failure reasons. Server and send-job messages stay diagnostic (log
//! them); apps pick their wording from the reason, like the Expo app's
//! `FailureCopy`.
use whisp_mls as mls;

/// Why a send or server call failed, for the app's wording.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, uniffi::Enum)]
pub enum FailureReason {
    /// No connection. Sends retry automatically.
    Offline,
    /// The session expired. Sign in again; queued whisps are kept.
    SignedOut,
    /// Sharing is not allowed (current Terms not accepted, or suspended).
    SharingRestricted,
    /// This device's encryption identity is not registered (yet). Reopen whisp.
    DeviceUnavailable,
    /// A recipient cannot receive encrypted whisps until they update whisp or
    /// open it again (no active device, or no unused keys of the conversation's
    /// encryption suite).
    RecipientUpdateRequired,
    /// Recipients changed while sending (left the group, unfriended, blocked).
    RecipientsChanged,
    /// The whisp, draft, or operation expired. Capture and send it again.
    Expired,
    /// The whisp was already viewed on this account.
    AlreadyViewed,
    /// The whisp was sent before this device was set up, so its key is not
    /// here yet. It stays unread, and opens once the sender's app shares the
    /// key again (`reshare_sent_keys` on their next foreground).
    SentBeforeDevice,
    /// None of the recipient's devices can open a sent whisp, and the device
    /// that sent it can no longer share its key (it was reset or removed).
    NotDelivered,
    /// The upload was rejected (too large, malformed).
    Rejected,
    /// The server is temporarily unavailable. Sends retry automatically.
    ServerUnavailable,
    /// The photo or video could not be compressed.
    Compression,
    /// Local storage failed (for example, the device is full).
    Storage,
    /// This app build is below the server's minimum supported version.
    UpdateRequired,
    /// No stable reason was given. Use generic wording.
    Unknown,
}

impl FailureReason {
    /// The `error.data.reason` codes `packages/api` sends (`MlsFailureReason`).
    pub(crate) fn from_server(reason: &str) -> Option<Self> {
        Some(match reason {
            "recipient_update_required" => Self::RecipientUpdateRequired,
            "recipients_changed" => Self::RecipientsChanged,
            "expired" => Self::Expired,
            "device_unavailable" => Self::DeviceUnavailable,
            "sharing_restricted" => Self::SharingRestricted,
            "already_viewed" => Self::AlreadyViewed,
            "sent_before_device" => Self::SentBeforeDevice,
            "update_required" => Self::UpdateRequired,
            _ => return None,
        })
    }

    pub(crate) fn from_send(reason: mls::SendReason) -> Self {
        match reason {
            mls::SendReason::Offline => Self::Offline,
            mls::SendReason::SignedOut => Self::SignedOut,
            mls::SendReason::SharingRestricted => Self::SharingRestricted,
            mls::SendReason::DeviceUnavailable => Self::DeviceUnavailable,
            mls::SendReason::RecipientUpdateRequired => Self::RecipientUpdateRequired,
            mls::SendReason::RecipientsChanged => Self::RecipientsChanged,
            mls::SendReason::Expired => Self::Expired,
            mls::SendReason::Rejected => Self::Rejected,
            mls::SendReason::ServerUnavailable => Self::ServerUnavailable,
            mls::SendReason::Compression => Self::Compression,
            mls::SendReason::Storage => Self::Storage,
            mls::SendReason::Unknown => Self::Unknown,
        }
    }
}
