//! Native secret storage injected into Rust. Rust decides what is secret
//! (session cookies, MLS storage keys); native decides how it is protected.
use crate::SecureStoreError;

/// Keychain (iOS) or Keystore-backed storage (Android), implemented natively.
///
/// Requirements for implementations:
/// - Device-only and not backed up: iOS `kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly`;
///   Android values encrypted with an Android Keystore key, backups disabled.
/// - Readable while the device is locked once it has been unlocked after boot:
///   background sends (BGProcessingTask, background `URLSession` relaunches,
///   WorkManager) need the session and MLS storage key to confirm delivery.
///   Android parity: the Keystore key for these values must not use
///   `setUnlockedDeviceRequired(true)` or user-authentication requirements.
/// - Throw `SecureStoreError::Locked` when an existing item is unreadable because
///   the device is locked (on iOS only before the first unlock after boot); Rust
///   maps it to `CoreError::ProtectedDataUnavailable`.
/// - Calls are synchronous and may arrive on any thread, including during a
///   background task. Rust never calls this from the constructor.
/// - `set` replaces any existing value atomically. `delete` of a missing key succeeds.
#[uniffi::export(callback_interface)]
pub trait SecureStore: Send + Sync {
    /// Returns `None` when no item exists for `key`.
    fn get(&self, key: String) -> Result<Option<Vec<u8>>, SecureStoreError>;
    fn set(&self, key: String, value: Vec<u8>) -> Result<(), SecureStoreError>;
    fn delete(&self, key: String) -> Result<(), SecureStoreError>;
}

/// Secure store keys owned by Rust. Native code must not read or write them.
pub(crate) mod keys {
    /// JSON `StoredSession`: Better Auth cookie jar plus the cached account.
    pub const SESSION: &str = "whisp.core.session.v1";
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;
    use std::{
        collections::HashMap,
        sync::{Arc, Mutex},
    };

    /// In-memory store whose lock state tests can toggle.
    #[derive(Clone, Default)]
    pub(crate) struct MemoryStore {
        pub values: Arc<Mutex<HashMap<String, Vec<u8>>>>,
        pub locked: Arc<Mutex<bool>>,
        gets: Arc<std::sync::atomic::AtomicUsize>,
    }

    impl MemoryStore {
        /// `get` calls so far, to count protected storage reads.
        pub(crate) fn reads(&self) -> usize {
            self.gets.load(std::sync::atomic::Ordering::SeqCst)
        }

        fn check(&self) -> Result<(), SecureStoreError> {
            if *self.locked.lock().expect("lock flag") {
                Err(SecureStoreError::Locked)
            } else {
                Ok(())
            }
        }
    }

    impl SecureStore for MemoryStore {
        fn get(&self, key: String) -> Result<Option<Vec<u8>>, SecureStoreError> {
            self.gets.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
            self.check()?;
            Ok(self.values.lock().expect("values").get(&key).cloned())
        }
        fn set(&self, key: String, value: Vec<u8>) -> Result<(), SecureStoreError> {
            self.check()?;
            self.values.lock().expect("values").insert(key, value);
            Ok(())
        }
        fn delete(&self, key: String) -> Result<(), SecureStoreError> {
            self.check()?;
            self.values.lock().expect("values").remove(&key);
            Ok(())
        }
    }
}
