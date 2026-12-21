//! Receipt access is independent of media availability and the unread-key queue.
use crate::{
    CoreError, WhispCore,
    client::blocking,
    device::{Device, lease},
    session::ActiveSession,
};
use serde::Deserialize;
use serde_json::{Value, json};
use whisp_mls::history::{Envelope, Reader, Receipt, Target};

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Pending {
    delivery_id: String,
    sender: String,
    recipient: String,
    target: Target,
    envelope: Envelope,
}

impl Device {
    pub(crate) async fn read_history<T: Send + 'static>(
        &self,
        read: impl FnOnce(&Reader, &str, &Device) -> T + Send + 'static,
    ) -> Result<T, CoreError> {
        let device = self.clone();
        let guard = lease(&self.root).await?;
        blocking(move || {
            let _guard = guard;
            device.check_manifest()?;
            let root = device.root_string();
            let reader = Reader::load(&root, &device.storage_key)?;
            Ok(read(&reader, &root, &device))
        })
        .await
    }
}

impl Pending {
    fn rewrap(&self, reader: &Reader, root: &str, device: &Device) -> Option<Value> {
        let participants = [self.sender.as_str(), self.recipient.as_str()];
        if !participants.contains(&device.user_id.as_str())
            || !participants.contains(&self.target.user())
            || self.target.device() == device.device_id
            || uuid::Uuid::parse_str(&self.delivery_id).is_err()
        {
            return None;
        }
        let receipt = Receipt {
            delivery: &self.delivery_id,
            sender: &self.sender,
            recipient: &self.recipient,
        };
        // An unauthenticated copy is never propagated, even if the server requested it.
        let verified = reader
            .open(root, &device.device_id, &receipt, &self.envelope)
            .ok()?;
        let ciphertext = verified.seal(root, &self.target).ok()?;
        Some(
            json!({"deliveryId":self.delivery_id,"deviceId":self.target.device(),"ciphertext":ciphertext}),
        )
    }
}

impl WhispCore {
    pub(crate) async fn sync_receipt_copies(
        &self,
        session: &ActiveSession,
        device: &Device,
    ) -> Result<(), CoreError> {
        // Bound foreground maintenance. Additional devices catch up on later runs.
        for _ in 0..4 {
            let response = self
                .api
                .query::<Vec<Pending>>(
                    &session.cookie,
                    "mls.pendingReceipts",
                    Some(json!({"deviceId":device.device_id})),
                )
                .await;
            let rows = self.authorized(session, response).await?;
            let count = rows.len();
            if count == 0 {
                break;
            }
            let copies = device
                .read_history(move |reader, root, device| {
                    rows.iter()
                        .filter_map(|row| row.rewrap(reader, root, device))
                        .collect::<Vec<_>>()
                })
                .await?;
            if copies.is_empty() {
                break;
            }
            self.ensure_device_current(device, "History sync").await?;
            let result = self
                .api
                .mutate::<Value>(
                    &session.cookie,
                    "mls.shareReceipts",
                    json!({"deviceId":device.device_id,"copies":copies}),
                )
                .await;
            self.authorized(session, result).await?;
            if count < 32 {
                break;
            }
        }
        Ok(())
    }
}
