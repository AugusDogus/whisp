//! Native secret storage injected into Rust. Rust decides what is secret
//! (session cookies, MLS storage keys); native decides how it is protected.
use crate::SecureStoreError;

/// Keychain (iOS) or Keystore-backed storage (Android), implemented natively.
///
/// Requirements for implementations:
/// - Device-only and not backed up (iOS `kSecAttrAccessibleWhenUnlockedThisDeviceOnly`,
///   Android Keystore-wrapped values with backups disabled).
/// - Throw `SecureStoreError::Locked` when an existing item is unreadable because
///   the device is locked; Rust maps it to `CoreError::ProtectedDataUnavailable`.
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
    }

    impl MemoryStore {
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
