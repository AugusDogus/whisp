//! Drives `whisp_mls` send jobs for native workers, mirroring the Expo native
//! senders (the retired React Native bridge's `WhispSendManager.swift` and
//! `WhispSendWorker.kt`): receipts are applied before advancing,
//! and Rust writes the multipart upload body the OS transfer streams verbatim.
use crate::{
    CoreError, FailureReason, HttpHeader, MediaKind, OutboxItem, OutboxStatus, RecipientDelivery,
    RecipientStatus, SendInterruption, SendRequest, SendStep, UploadTransfer, WhispCore,
    client::blocking,
    device::{AccountPaths, Device, DeviceAccess, UPLOADTHING_VERSION},
    send::{TransferReceipt, TransferTag},
    sent_kinds::SentKinds,
    session::ActiveSession,
};
use serde_json::json;
use std::{
    fs,
    io::Write,
    path::{Path, PathBuf},
    time::SystemTime,
};
use whisp_mls as mls;

impl WhispCore {
    async fn send_device(
        &self,
        access: DeviceAccess,
    ) -> Result<(ActiveSession, Device, String), CoreError> {
        let session = self.active_session().await?;
        let device = self.device(&session, access).await?;
        let config = device.mls_config(
            &session.cookie,
            self.api.base_url(),
            self.config.allow_cleartext,
        );
        Ok((session, device, config))
    }

    pub(crate) async fn enqueue_send_impl(
        &self,
        request: SendRequest,
    ) -> Result<String, CoreError> {
        self.enqueue_job(
            request.source_path,
            request.media_kind,
            request.recipient_ids,
            None,
        )
        .await
    }

    /// Queues a direct (`recipients`) or group (`group_id`) send job.
    pub(crate) async fn enqueue_job(
        &self,
        source_path: String,
        media_kind: MediaKind,
        recipients: Vec<String>,
        group_id: Option<String>,
    ) -> Result<String, CoreError> {
        let epoch = self.account_epoch();
        let source = PathBuf::from(&source_path);
        if !blocking(move || Ok(source.is_file())).await? {
            return Err(CoreError::input(
                "source_path",
                "must be an existing, readable file",
            ));
        }
        let (session, device, config) = self.send_device(DeviceAccess::CreateIfMissing).await?;
        let input = json!({
            "id": mls::new_id(),
            "deviceId": device.device_id,
            "source": source_path,
            "kind": match media_kind {
                MediaKind::Photo => "photo",
                MediaKind::Video => "video",
            },
            "recipients": recipients,
            "groupId": group_id,
        })
        .to_string();
        let enqueue_config = config.clone();
        let job_id = blocking(move || Ok(mls::enqueue_send_job(enqueue_config, input)?)).await?;
        self.republish_outbox(epoch, &session.account.id, config)
            .await?;
        Ok(job_id)
    }

    pub(crate) async fn outbox_impl(&self) -> Result<Vec<OutboxItem>, CoreError> {
        let epoch = self.account_epoch();
        match self.send_device(DeviceAccess::Existing).await {
            Ok((session, _, config)) => {
                self.publish_outbox(epoch, &session.account.id, config)
                    .await
            }
            // No identity yet means no jobs were ever queued for this account.
            Err(CoreError::NotFound { .. }) => self.in_account(epoch, "outbox refresh", || {
                self.outbox.publish(Vec::new());
                self.publish_views();
                Ok(Vec::new())
            }),
            Err(other) => Err(other),
        }
    }

    pub(crate) async fn retry_send_impl(&self, job_id: String) -> Result<(), CoreError> {
        let epoch = self.account_epoch();
        let tag_job = parse_job_id(&job_id)?;
        let (session, device, config) = self.send_device(DeviceAccess::Existing).await?;
        let job_config = config.clone();
        blocking(move || {
            require_job(&device, &tag_job)?;
            Ok(mls::retry_send_job(job_config, job_id)?)
        })
        .await?;
        self.republish_outbox(epoch, &session.account.id, config)
            .await?;
        Ok(())
    }

    /// Releases `session`'s sends that stopped because the server refused an
    /// earlier session, so signing back in to the same account resumes them.
    /// Their upload phase is kept, exactly as for an explicit retry. Jobs live
    /// under their own account's directory, so no other account's are touched.
    pub(crate) async fn release_signed_out_sends(
        &self,
        session: &ActiveSession,
    ) -> Result<(), CoreError> {
        let device = match self.device(session, DeviceAccess::Existing).await {
            Err(CoreError::NotFound { .. }) => return Ok(()),
            other => other?,
        };
        let config = device.mls_config(
            &session.cookie,
            self.api.base_url(),
            self.config.allow_cleartext,
        );
        blocking(move || {
            for job in mls::send_job_statuses(config.clone())? {
                if matches!(job.status, mls::SendStatus::Blocked)
                    && job.reason == Some(mls::SendReason::SignedOut)
                {
                    mls::retry_send_job(config.clone(), job.id)?;
                }
            }
            Ok(())
        })
        .await
    }

    pub(crate) async fn dismiss_send_impl(&self, job_id: String) -> Result<(), CoreError> {
        let epoch = self.account_epoch();
        parse_job_id(&job_id)?;
        let (session, _, config) = match self.send_device(DeviceAccess::Existing).await {
            Err(CoreError::NotFound { .. }) => return Ok(()),
            other => other?,
        };
        let job_config = config.clone();
        blocking(move || Ok(mls::acknowledge_send_job(job_config, job_id)?)).await?;
        self.republish_outbox(epoch, &session.account.id, config)
            .await?;
        Ok(())
    }

    pub(crate) async fn advance_send_impl(&self, job_id: String) -> Result<SendStep, CoreError> {
        let epoch = self.account_epoch();
        let job = parse_job_id(&job_id)?;
        let (session, device, config) = self.send_device(DeviceAccess::Existing).await?;
        let tag = TransferTag {
            device_id: parse_device_id(&device.device_id)?,
            job_id: job,
        };
        let receipt = TransferReceipt::path(&self.config, &tag);
        let job_config = config.clone();
        let step = blocking(move || {
            require_job(&device, &tag.job_id)?;
            if let Some(step) = apply_receipt(&receipt, &tag, &job_config, &job_id)? {
                return step_for_native(step, &tag);
            }
            step_for_native(mls::advance_send_job(job_config, job_id)?, &tag)
        })
        .await?;
        self.republish_outbox(epoch, &session.account.id, config)
            .await?;
        Ok(step)
    }

    pub(crate) async fn report_send_interruption_impl(
        &self,
        job_id: String,
        reason: SendInterruption,
    ) -> Result<SendStep, CoreError> {
        let epoch = self.account_epoch();
        let job = parse_job_id(&job_id)?;
        let (session, device, config) = self.send_device(DeviceAccess::Existing).await?;
        let tag = TransferTag {
            device_id: parse_device_id(&device.device_id)?,
            job_id: job,
        };
        let job_config = config.clone();
        let step = blocking(move || {
            require_job(&device, &tag.job_id)?;
            let reason = match reason {
                SendInterruption::Compression => mls::SendInterruption::Compression,
                SendInterruption::Transfer => mls::SendInterruption::Transfer,
                SendInterruption::Storage => mls::SendInterruption::Storage,
            };
            step_for_native(mls::pause_send_job(job_config, job_id, reason)?, &tag)
        })
        .await?;
        self.republish_outbox(epoch, &session.account.id, config)
            .await?;
        Ok(step)
    }

    /// Lists every job (oldest first) and publishes the snapshot, unless the
    /// account changed since `epoch` (`AccountChanged`).
    async fn publish_outbox(
        &self,
        epoch: u64,
        user_id: &str,
        config: String,
    ) -> Result<Vec<OutboxItem>, CoreError> {
        let kinds_path = AccountPaths::new(&self.config.app_data_dir, user_id).sent_kinds;
        let (items, kinds) = blocking(move || {
            let items = mls::send_job_statuses(config)?
                .into_iter()
                .map(outbox_item)
                .collect::<Vec<_>>();
            let kinds = SentKinds::remember(&kinds_path, &items, SystemTime::now())?;
            Ok((items, kinds))
        })
        .await?;
        self.in_account(epoch, "outbox refresh", || {
            if let Ok(mut sent_kinds) = self.sent_kinds.lock() {
                *sent_kinds = kinds;
            }
            self.outbox.publish(items.clone());
            self.publish_views();
            Ok(())
        })?;
        Ok(items)
    }

    /// Publishes after a mutation. The mutation already happened durably for
    /// its own account; only a snapshot from a previous account is dropped.
    async fn republish_outbox(
        &self,
        epoch: u64,
        user_id: &str,
        config: String,
    ) -> Result<(), CoreError> {
        match self.publish_outbox(epoch, user_id, config).await {
            Ok(_) | Err(CoreError::AccountChanged { .. }) => Ok(()),
            Err(other) => Err(other),
        }
    }
}

fn parse_job_id(job_id: &str) -> Result<uuid::Uuid, CoreError> {
    uuid::Uuid::try_parse(job_id)
        .ok()
        .filter(|id| id.hyphenated().to_string() == job_id)
        .ok_or_else(|| CoreError::input("job_id", "must be a job ID returned by enqueue_send"))
}

fn parse_device_id(device_id: &str) -> Result<uuid::Uuid, CoreError> {
    uuid::Uuid::try_parse(device_id)
        .map_err(|_| CoreError::storage("device manifest decoding", "the device ID is invalid"))
}

fn job_dir(device: &Device, job_id: &uuid::Uuid) -> PathBuf {
    device.root.join("sends").join(job_id.to_string())
}

fn require_job(device: &Device, job_id: &uuid::Uuid) -> Result<(), CoreError> {
    if job_dir(device, job_id).join("job.age").is_file() {
        Ok(())
    } else {
        Err(CoreError::NotFound {
            what: "This queued whisp".into(),
        })
    }
}

/// Applies a transfer receipt recorded by `record_transfer_result`. A failed
/// transfer pauses the job for an automatic retry and returns that step.
fn apply_receipt(
    path: &Path,
    tag: &TransferTag,
    config: &str,
    job_id: &str,
) -> Result<Option<mls::SendStep>, CoreError> {
    let text = match fs::read_to_string(path) {
        Ok(text) => text,
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => return Ok(None),
        Err(error) => return Err(CoreError::storage("transfer receipt read", error)),
    };
    let success = TransferReceipt::succeeded(&text, tag);
    mls::complete_send_upload(config.to_owned(), job_id.to_owned(), success)?;
    match fs::remove_file(path) {
        Err(error) if error.kind() != std::io::ErrorKind::NotFound => {
            return Err(CoreError::storage("transfer receipt removal", error));
        }
        _ => (),
    }
    if success {
        return Ok(None);
    }
    Ok(Some(mls::pause_send_job(
        config.to_owned(),
        job_id.to_owned(),
        mls::SendInterruption::Transfer,
    )?))
}

fn step_for_native(step: mls::SendStep, tag: &TransferTag) -> Result<SendStep, CoreError> {
    Ok(match step {
        mls::SendStep::Compress {
            kind,
            source,
            output,
        } => SendStep::Compress {
            media_kind: media_kind(kind),
            source_path: source,
            output_path: output,
        },
        mls::SendStep::Upload { transfer } => {
            let ciphertext = PathBuf::from(&transfer.file);
            let directory = ciphertext.parent().ok_or_else(|| {
                CoreError::storage(
                    "upload body creation",
                    "the ciphertext has no job directory",
                )
            })?;
            let (body, boundary) = write_multipart(directory, &transfer.id, &ciphertext)?;
            SendStep::Upload {
                transfer: UploadTransfer {
                    tag: tag.to_string(),
                    job_id: transfer.id,
                    method: "PUT".into(),
                    url: transfer.url,
                    headers: vec![
                        HttpHeader {
                            name: "Content-Type".into(),
                            value: format!("multipart/form-data; boundary={boundary}"),
                        },
                        HttpHeader {
                            name: "x-uploadthing-version".into(),
                            value: UPLOADTHING_VERSION.into(),
                        },
                    ],
                    body_path: body.to_string_lossy().into_owned(),
                },
            }
        }
        mls::SendStep::Confirm => SendStep::AwaitDeliveryConfirmation,
        mls::SendStep::Continue => SendStep::Continue,
        mls::SendStep::Sent => SendStep::Sent,
        mls::SendStep::Failed { message } => SendStep::Failed { reason: message },
        mls::SendStep::Paused { failure } => match failure.disposition {
            mls::SendDisposition::Retry => SendStep::RetryLater {
                reason: failure.message,
            },
            mls::SendDisposition::Blocked => SendStep::Blocked {
                reason: failure.message,
            },
            mls::SendDisposition::Terminal => SendStep::Failed {
                reason: failure.message,
            },
        },
    })
}

/// Writes `<job dir>/multipart`: one `file` part holding the ciphertext, the
/// same body the Expo native senders build. Reuses an intact existing body and
/// replaces it atomically otherwise, so an in-flight OS transfer reading the
/// old file is never corrupted.
fn write_multipart(
    directory: &Path,
    job_id: &str,
    ciphertext: &Path,
) -> Result<(PathBuf, String), CoreError> {
    let boundary = format!("whisp-{job_id}");
    let head = format!(
        "--{boundary}\r\nContent-Disposition: form-data; name=\"file\"; filename=\"{job_id}.age\"\r\nContent-Type: application/octet-stream\r\n\r\n"
    );
    let tail = format!("\r\n--{boundary}--\r\n");
    let size = fs::metadata(ciphertext)
        .map_err(|e| CoreError::storage("ciphertext metadata read", e))?
        .len();
    let expected = head.len() as u64 + size + tail.len() as u64;
    let body = directory.join("multipart");
    if fs::metadata(&body).is_ok_and(|m| m.len() == expected) {
        return Ok((body, boundary));
    }
    let temporary = directory.join(format!("multipart.{}.partial", mls::new_id()));
    let result = (|| {
        let mut options = fs::OpenOptions::new();
        options.write(true).create_new(true);
        #[cfg(unix)]
        {
            use std::os::unix::fs::OpenOptionsExt;
            options.mode(0o600);
        }
        let mut output = options.open(&temporary)?;
        output.write_all(head.as_bytes())?;
        std::io::copy(&mut fs::File::open(ciphertext)?, &mut output)?;
        output.write_all(tail.as_bytes())?;
        output.sync_all()?;
        fs::rename(&temporary, &body)?;
        fs::File::open(directory)?.sync_all()
    })();
    if let Err(error) = result {
        let _ = fs::remove_file(&temporary);
        return Err(CoreError::storage("upload body creation", error));
    }
    Ok((body, boundary))
}

fn media_kind(kind: mls::MediaKind) -> MediaKind {
    match kind {
        mls::MediaKind::Photo => MediaKind::Photo,
        mls::MediaKind::Video => MediaKind::Video,
    }
}

fn outbox_item(job: mls::SendJobStatus) -> OutboxItem {
    let failure = job.reason.map(FailureReason::from_send);
    let recipients = job
        .recipients
        .iter()
        .map(|user_id| RecipientDelivery {
            user_id: user_id.clone(),
            status: match job.status {
                mls::SendStatus::Uploading | mls::SendStatus::Blocked => RecipientStatus::Pending,
                mls::SendStatus::Sent if job.delivered.contains(user_id) => {
                    RecipientStatus::Delivered
                }
                mls::SendStatus::Sent | mls::SendStatus::Failed => RecipientStatus::Skipped,
            },
        })
        .collect();
    OutboxItem {
        job_id: job.id,
        media_kind: media_kind(job.kind),
        recipient_ids: job.recipients,
        created_at: crate::timestamp::system_time(
            i64::try_from(job.created_at).unwrap_or(i64::MAX),
        ),
        group_id: job.group_id,
        recipients,
        status: match job.status {
            mls::SendStatus::Uploading => OutboxStatus::Sending {
                last_error: job.error,
                last_failure: failure,
            },
            mls::SendStatus::Blocked => OutboxStatus::Blocked {
                reason: job
                    .error
                    .unwrap_or_else(|| "This whisp needs attention. Retry to continue.".into()),
                failure: failure.unwrap_or(FailureReason::Unknown),
            },
            mls::SendStatus::Sent => OutboxStatus::Sent,
            mls::SendStatus::Failed => OutboxStatus::Failed {
                reason: job
                    .error
                    .unwrap_or_else(|| "This whisp could not be sent.".into()),
                failure: failure.unwrap_or(FailureReason::Unknown),
            },
        },
    }
}

#[cfg(test)]
#[path = "outbox_tests.rs"]
mod tests;
