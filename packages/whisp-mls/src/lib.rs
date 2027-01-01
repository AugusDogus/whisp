mod attachment;
pub use attachment::*;
mod client;
mod device_lock;
pub use device_lock::*;
mod conversation;
pub use conversation::{
    forget_native_descriptor, forget_native_descriptor_locked, read_native_descriptor,
    read_native_descriptor_locked, read_native_descriptors, read_native_descriptors_locked,
    recover_native_conversation_locked, sync_native_conversation, sync_native_conversation_locked,
};
mod send_api;
mod send_types;
pub use send_types::*;
mod send_job;
pub use send_job::*;
mod error;
mod held;
pub mod history;
pub use held::{reshare_held_whisps, reshare_held_whisps_locked};

pub use client::{
    DeviceCredential, Invitation, MlsCiphersuite, MlsClient, OpenedState, ReceivedMessage,
};
pub use error::MlsError;

uniffi::setup_scaffolding!();
