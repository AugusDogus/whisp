//! Typed failures crossing the FFI boundary. Native code switches on the case;
//! the Display text is a user-presentable fallback and never contains cookies,
//! keys, signed URLs, or raw server bodies.

/// Every fallible `WhispCore` call returns one of these cases.
///
/// Swift: `CoreError` (`catch CoreError.NotSignedIn`; `error.localizedDescription`
/// is the Display text). Kotlin: `CoreException` (`catch (e: CoreException.NotSignedIn)`;
/// `e.toString()` is the Display text).
#[derive(Debug, Clone, PartialEq, Eq, thiserror::Error, uniffi::Error)]
#[uniffi::export(Display)]
pub enum CoreError {
    /// No stored session. Show sign-in.
    #[error("Sign in to whisp to continue.")]
    NotSignedIn,
    /// The server rejected the stored session. Rust has already cleared it and
    /// emitted `SessionState::SignedOut`. Queued sends stay on disk.
    #[error("Your whisp session expired. Sign in again; queued whisps are preserved.")]
    Unauthorized,
    /// Transport failure before a usable response. Safe to retry.
    #[error("whisp could not reach the server: {reason}. Check your connection and retry.")]
    Network { reason: String },
    /// The server answered with a non-success status other than 401.
    /// `reason` is diagnostic text; pick wording from `failure` when set.
    #[error("The whisp server could not complete {operation} (HTTP {status}). {reason}")]
    Server {
        operation: String,
        status: u16,
        reason: String,
        /// The stable reason the server gave (`error.data.reason`), if any.
        failure: Option<crate::FailureReason>,
    },
    /// The web sign-in returned without a usable session (provider error,
    /// missing cookie, malformed callback). Start sign-in again.
    #[error("Sign-in did not complete: {reason}. Try signing in again.")]
    SignInFailed { reason: String },
    /// Malformed, unauthenticated, or out-of-order protocol data (tRPC payloads,
    /// MLS, attachment crypto). Not retryable without a state change.
    #[error("{operation} failed: {reason}")]
    ProtocolFailure { operation: String, reason: String },
    /// Local file system or secure storage failure. Data already on disk is kept.
    #[error("Local storage failed during {operation}: {reason}")]
    Storage { operation: String, reason: String },
    /// Keychain/Keystore items are unreadable until the device is unlocked.
    /// Background workers should reschedule; nothing was lost.
    #[error(
        "Protected data is unavailable until the device is unlocked. Nothing was lost; retry after unlocking."
    )]
    ProtectedDataUnavailable,
    /// The signed-in account or encryption device changed while the operation ran.
    #[error("The signed-in account changed during {operation}. Retry on the current account.")]
    AccountChanged { operation: String },
    /// A caller-supplied argument was rejected before any side effect.
    #[error("Invalid {field}: {requirement}")]
    InvalidInput { field: String, requirement: String },
    /// The referenced send job, delivery, or opened whisp does not exist (anymore).
    #[error("{what} was not found. Refresh and try again.")]
    NotFound { what: String },
    /// The call is part of the contract but its Rust implementation has not
    /// landed yet. No state was changed.
    #[error("{operation} is not implemented in whisp-core yet. No state was changed.")]
    NotImplemented { operation: String },
}

impl CoreError {
    pub(crate) fn input(field: &str, requirement: &str) -> Self {
        Self::InvalidInput {
            field: field.into(),
            requirement: requirement.into(),
        }
    }

    pub(crate) fn storage(operation: &str, reason: impl std::fmt::Display) -> Self {
        Self::Storage {
            operation: operation.into(),
            reason: reason.to_string(),
        }
    }
}

/// `whisp_mls` failures. Its messages are already free of secrets and URLs.
impl From<whisp_mls::MlsError> for CoreError {
    fn from(error: whisp_mls::MlsError) -> Self {
        use whisp_mls::MlsError;
        match error {
            MlsError::Transport => Self::Network {
                reason: "the connection failed".into(),
            },
            MlsError::Request { status: 401, .. } => Self::Unauthorized,
            MlsError::Request {
                operation,
                status,
                recovery,
                reason,
            } => Self::Server {
                operation,
                status,
                reason: recovery,
                failure: reason
                    .as_deref()
                    .and_then(crate::FailureReason::from_server),
            },
            MlsError::Protocol {
                operation,
                recovery,
            } => Self::ProtocolFailure {
                operation,
                reason: recovery,
            },
            MlsError::ConversationStateLost { reason, .. } => Self::ProtocolFailure {
                operation: "conversation state recovery".into(),
                reason: format!(
                    "{reason}. This conversation was reset for future whisps; other conversations and queued sends remain intact."
                ),
            },
            MlsError::InvalidInput { field, requirement } => Self::ProtocolFailure {
                operation: format!("encryption input {field}"),
                reason: requirement,
            },
            other => Self::ProtocolFailure {
                operation: "encryption state".into(),
                reason: other.to_string(),
            },
        }
    }
}

/// Errors a native `SecureStore` implementation throws.
///
/// Swift: `throw SecureStoreError.locked`. Kotlin: `throw SecureStoreException.Locked()`.
#[derive(Debug, Clone, PartialEq, Eq, thiserror::Error, uniffi::Error)]
pub enum SecureStoreError {
    /// The item exists but is inaccessible while the device is locked
    /// (iOS `errSecInteractionNotAllowed`, Android `UserNotAuthenticatedException`).
    #[error("Secure storage is locked until the device is unlocked.")]
    Locked,
    /// Any other Keychain/Keystore failure. `reason` must not contain secret values.
    #[error("Secure storage failed: {reason}")]
    Failure { reason: String },
}

impl From<uniffi::UnexpectedUniFFICallbackError> for SecureStoreError {
    fn from(error: uniffi::UnexpectedUniFFICallbackError) -> Self {
        Self::Failure {
            reason: format!("unexpected native secure store error: {}", error.reason),
        }
    }
}

impl From<SecureStoreError> for CoreError {
    fn from(error: SecureStoreError) -> Self {
        match error {
            SecureStoreError::Locked => Self::ProtectedDataUnavailable,
            SecureStoreError::Failure { reason } => Self::Storage {
                operation: "secure storage access".into(),
                reason,
            },
        }
    }
}
