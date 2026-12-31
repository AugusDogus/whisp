//! A bounded, memory-only warmup of encrypted attachments. No credentials,
//! decryption, media keys or display claims are needed for a CDN transfer.
use crate::{api::Api, inbox::Delivery};
use reqwest::Url;
use std::{
    collections::HashMap,
    pin::pin,
    sync::{
        Arc,
        atomic::{AtomicBool, Ordering},
    },
    time::Duration,
};
use tokio::task::JoinHandle;

const MAX_FILES: usize = 2;
const MAX_BYTES: usize = 6 * 1024 * 1024;
const SPECULATIVE_TIMEOUT: Duration = Duration::from_secs(8);

struct Job {
    handle: JoinHandle<Option<Vec<u8>>>,
    claimed: Arc<AtomicBool>,
}

#[derive(Default)]
pub(crate) struct Prefetch {
    jobs: HashMap<String, Job>,
}

impl Prefetch {
    /// Reuse active transfers and remember misses until they leave the
    /// window. A large video must not be requested every five seconds.
    pub(crate) fn update(&mut self, api: &Arc<Api>, deliveries: &[Delivery]) {
        self.update_with_timeout(api, deliveries, SPECULATIVE_TIMEOUT);
    }

    fn update_with_timeout(
        &mut self,
        api: &Arc<Api>,
        deliveries: &[Delivery],
        speculative_timeout: Duration,
    ) {
        // Newest conversations first, but each opens its oldest unread first.
        let mut first = HashMap::new();
        for item in deliveries {
            first.insert(item.conversation(), item);
        }
        let selected: Vec<_> = deliveries
            .iter()
            .filter_map(|item| first.remove(&item.conversation()))
            .filter_map(Delivery::encrypted_url)
            .take(MAX_FILES)
            .collect();
        self.jobs.retain(|url, job| {
            let keep = selected.contains(&url.as_str());
            if !keep {
                job.handle.abort();
            }
            keep
        });
        for url in selected {
            self.jobs.entry(url.to_string()).or_insert_with(|| {
                let api = Arc::clone(api);
                let url = url.to_owned();
                let claimed = Arc::new(AtomicBool::new(false));
                let task_claimed = Arc::clone(&claimed);
                let handle = tokio::spawn(async move {
                    let mut download = pin!(fetch(&api, &url));
                    tokio::select! {
                        result = &mut download => result,
                        () = tokio::time::sleep(speculative_timeout) => {
                            // Once a viewer is actively waiting on this transfer,
                            // let it finish instead of restarting from zero.
                            if task_claimed.load(Ordering::Acquire) {
                                download.await
                            } else {
                                None
                            }
                        }
                    }
                });
                Job { handle, claimed }
            });
        }
    }

    pub(crate) fn take(&mut self, url: &str) -> Option<JoinHandle<Option<Vec<u8>>>> {
        let job = self.jobs.remove(url)?;
        job.claimed.store(true, Ordering::Release);
        Some(job.handle)
    }
}

impl Drop for Prefetch {
    fn drop(&mut self) {
        for job in self.jobs.values() {
            job.handle.abort();
        }
    }
}

async fn fetch(api: &Api, url: &str) -> Option<Vec<u8>> {
    let parsed = Url::parse(url).ok()?;
    let host = parsed.host_str()?;
    // Never speculatively contact an arbitrary third party from an inbox row.
    if !(parsed.scheme() == "https" && (host.ends_with(".ufs.sh") || host == "utfs.io")
        || parsed.scheme() == "http" && matches!(host, "localhost" | "127.0.0.1" | "10.0.2.2"))
    {
        return None;
    }
    let mut response = api.media_response(url).await.ok()?;
    let len = usize::try_from(response.content_length()?).ok()?;
    if len == 0 || len > MAX_BYTES {
        return None;
    }
    let mut bytes = Vec::with_capacity(len);
    while let Some(chunk) = response.chunk().await.ok()? {
        if bytes.len() + chunk.len() > len {
            return None;
        }
        bytes.extend_from_slice(&chunk);
    }
    (bytes.len() == len && bytes.starts_with(b"age-encryption.org/v1\n")).then_some(bytes)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::test_server::{MockServer, Response};
    use serde_json::json;
    use std::sync::atomic::AtomicUsize;

    fn delivery(url: &str) -> Delivery {
        serde_json::from_value(json!({
            "deliveryId": "d-1",
            "messageId": "m-1",
            "senderId": "alice",
            "groupId": null,
            "fileUrl": url,
            "mimeType": "application/vnd.whisp.mls.v1",
            "createdAt": 0,
            "conversationId": null,
        }))
        .expect("delivery json")
    }

    #[tokio::test]
    async fn claimed_slow_prefetch_continues_past_speculative_timeout() {
        let requests = Arc::new(AtomicUsize::new(0));
        let count = Arc::clone(&requests);
        let payload = b"age-encryption.org/v1\npayload".to_vec();
        let body = payload.clone();
        let server = MockServer::start(move |_| {
            count.fetch_add(1, Ordering::SeqCst);
            std::thread::sleep(Duration::from_millis(120));
            Response::bytes(200, &body)
        });
        let api = Arc::new(Api::new(&server.base_url, "ios", "whisp", true));
        let url = format!("{}/f/slow", server.base_url);

        // Claimed before the 40ms speculative cutoff: completes on the same request.
        let mut prefetch = Prefetch::default();
        prefetch.update_with_timeout(&api, &[delivery(&url)], Duration::from_millis(40));
        let handle = prefetch.take(&url).expect("claimed job");
        assert_eq!(handle.await.expect("join"), Some(payload));
        assert_eq!(requests.load(Ordering::SeqCst), 1);

        // Unclaimed transfer stops at the speculative timeout.
        let mut unclaimed = Prefetch::default();
        unclaimed.update_with_timeout(&api, &[delivery(&url)], Duration::from_millis(40));
        tokio::time::sleep(Duration::from_millis(80)).await;
        let handle = unclaimed.take(&url).expect("timed out job");
        assert_eq!(handle.await.expect("join"), None);
    }
}
