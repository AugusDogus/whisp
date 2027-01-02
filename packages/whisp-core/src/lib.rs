//! whisp-core: the shared Rust core of the native whisp apps.
//!
//! Rust owns the session, API client, domain models, MLS, attachment crypto,
//! and the send journal. Native code owns UI, camera, compression, OS
//! scheduling, secure storage (`SecureStore`), and the OAuth web session.
//! See `docs/native/core-contract.md` for the full contract.
mod api;
mod auth;
mod config;
mod cookies;
mod device;
#[cfg(test)]
mod foreign_poll;
mod outbox;
mod superjson;
#[cfg(test)]
mod test_server;
mod timestamp;
pub use config::{CoreConfig, Platform, TransportSecurity};
mod client;
pub use client::{DeviceInfo, WhispCore, core_version};
mod error;
pub use error::{CoreError, SecureStoreError};
mod encryption;
pub use encryption::{ConversationEncryption, ConversationTarget};
mod failure;
pub use failure::FailureReason;
mod account;
pub use account::{EncryptionResetPreview, RegisteredDevice};
mod friend_link;
pub use friend_link::{add_friend_link, parse_add_friend_link};
mod friends;
pub use friends::{
    Friend, FriendActivity, FriendHistoryEntry, FriendHistoryPage, FriendRequest, FriendshipStats,
    HistoryFilter, PendingSendState, Relationship, UserSearchResult,
};
mod groups;
mod history;
mod history_cache;
pub use groups::{
    GroupDetails, GroupHistoryEntry, GroupHistoryViewer, GroupMember, GroupMemberAvatar,
    GroupSendRequest, GroupSummary,
};
mod inbox;
pub use inbox::{InboxItem, OpenedWhisp};
mod listeners;
mod lists_cache;
mod live;
mod media;
mod migration;
pub use listeners::{
    FriendRequestsListener, FriendsListener, GroupInboxListener, GroupsListener,
    InboxCountsListener, InboxListener, OutboxListener, ReplaysListener, SessionListener,
    Subscription,
};
pub use migration::{
    LegacyAccountFailure, LegacyAccountImport, LegacyAccountResult, LegacyImportFailure,
    LegacyImportOutcome, LegacyImportReport, LegacyImportStatus, LegacyImporter, LegacyInstall,
    LegacySecureItem, LegacySecureItems, LegacySessionImport,
};
mod notifications;
pub use notifications::{
    ApnsEnvironment, NotificationPreferences, NotificationTarget, PushRegistration, PushService,
    parse_notification,
};
mod prefetch;
mod profile;
mod receipts;
mod replay;
pub use replay::ReplayableFriend;
mod sent_kinds;
pub use profile::{DiscordCosmetics, DiscordProfile, GuildTag, ProfileRefresh};
mod safety;
pub use safety::{BlockedUser, ReportReason, ReportRequest, SafetyStatus, content_policy_version};
mod sent;
pub use sent::SentWhisp;
mod views;
mod wake;
pub use views::InboxCounts;
mod secure_store;
pub use secure_store::SecureStore;
mod send;
pub use send::{
    HttpHeader, MediaKind, OutboxItem, OutboxStatus, RecipientDelivery, RecipientStatus,
    SendInterruption, SendRequest, SendStep, TransferOutcome, UploadTransfer,
};
mod session;
pub use session::{Account, AuthProvider, SessionState, SignInRequest};
mod version;
pub use version::AppUpdatePolicy;

uniffi::setup_scaffolding!();
