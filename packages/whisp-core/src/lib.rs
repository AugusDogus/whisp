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
mod friends;
pub use friends::Friend;
mod inbox;
pub use inbox::{InboxItem, OpenedWhisp};
mod listeners;
pub use listeners::{InboxListener, OutboxListener, SessionListener, Subscription};
mod secure_store;
pub use secure_store::SecureStore;
mod send;
pub use send::{
    HttpHeader, MediaKind, OutboxItem, OutboxStatus, SendInterruption, SendRequest, SendStep,
    TransferOutcome, UploadTransfer,
};
mod session;
pub use session::{Account, AuthProvider, SessionState, SignInRequest};

uniffi::setup_scaffolding!();
